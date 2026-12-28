package com.automattic.simplenote

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import android.view.KeyEvent
import android.view.View
import android.webkit.WebView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.MatchOffsetHighlighter
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.widgets.CheckableSpan
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.RemoteChange
import com.simperium.util.JSONDiff
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.reset
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext

/**
 * An autosave copies the editor's text on the main thread and stores the copy in the background. The text, the note
 * the pane shows and the stored note can all change in between, so these tests hold the background part until the
 * change under test has happened. The production Simplenote application runs, because the editor loads its notes from
 * the application's notes bucket. Robolectric's Bouncy Castle refuses version 1 BKS key stores unless told otherwise,
 * and the Simperium client loads one for its pinned certificates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletPaneAutosaveTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>
    private var savedContents: SavedContents? = null
    private var bucketSpy: Bucket<Note>? = null

    @Before
    fun prepareApplication() {
        application = ApplicationProvider.getApplicationContext()
        holdSheetAnimations()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun closeNotes() {
        savedContents?.let { application.mBuckets.notes.removeOnSaveObjectListener(it) }
        // Its answers hold this test, and with it the activity.
        bucketSpy?.let { reset(it) }
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun anAutosaveReadsTheTextOnTheMainThreadOnly() {
        openNotes()
        val reads = recordTextReads()
        editor().setText(TYPED_CONTENT)

        autosave().run()
        waitUntil("the typing is stored") { storedContent(OPEN_KEY) == TYPED_CONTENT }

        assertEquals(emptyList<String>(), reads.inBackground.toList())
    }

    @Test
    fun aRemoteChangeMergesWithTextReadOnTheMainThreadOnly() {
        openNotes()
        markSynced(OPEN_KEY)
        val reads = recordTextReads()
        editor().setText(TYPED_CONTENT)

        // Simperium merges changes from other devices on a thread of its own.
        val merge = thread { applyRemoteHeading(OPEN_KEY) }
        waitUntil("the change is merged") { !merge.isAlive }
        settle()

        assertEquals(emptyList<String>(), reads.inBackground.toList())
        assertEquals(HEADING + TYPED_CONTENT, editor().plainTextContent)
        assertEquals(HEADING + TYPED_CONTENT, storedContent(OPEN_KEY))
    }

    @Test
    fun anAutosaveExportsALongChecklistOnceOnTheMainThread() {
        openNotes(openContent = (1..CHECKLIST_ITEMS).joinToString("\n") { "- [ ] Item $it" })
        val reads = recordTextReads()
        editor().append("!")
        val background = holdBackgroundSaves()
        val length = editor().length()
        reads.clear()

        autosave().run()

        // Every character that isn't a checkbox once, and the start and end of every checkbox once.
        assertEquals(length - CHECKLIST_ITEMS, reads.charactersOnMain)
        assertEquals(listOf<Class<*>?>(CheckableSpan::class.java), reads.spanQueriesOnMain)
        assertEquals(2 * CHECKLIST_ITEMS, reads.spanPositionsOnMain)

        background.runNext()

        assertEquals(emptyList<String>(), reads.inBackground.toList())
        assertTrue(newestContent(OPEN_KEY).endsWith("- [ ] Item $CHECKLIST_ITEMS!"))
    }

    @Test
    fun aNewerSaveIsNotOverwrittenByAnEarlierCopy() {
        openNotes()
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()

        editor().setText(NEWER_CONTENT)
        val saveCount = pane().saveNoteNow()
        background.runNext()

        assertEquals(NEWER_CONTENT, newestContent(OPEN_KEY))
        assertEquals("the earlier copy counted as a save", saveCount, pane().saveNoteNow())
    }

    @Test
    fun aCheckboxSavedBeforeItsTapIsReportedIsNotOverwrittenByAnEarlierCopy() {
        openNotes(openContent = "- [ ] Milk")
        val background = holdBackgroundSaves()
        editor().append(" and eggs")
        autosave().run()

        // A tap changes the box at once, but the editor only hears of it from a message posted for later.
        editor().text.getSpans(0, editor().length(), CheckableSpan::class.java).single().isChecked = true
        pane().saveNoteNow()
        background.runNext()

        assertEquals("- [x] Milk and eggs", newestContent(OPEN_KEY))
    }

    @Test
    fun textTypedAfterTheCopyIsStoredInsteadOfTheCopy() {
        openNotes()
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()

        editor().append(", and more")
        background.runNext()
        assertEquals(OPEN_CONTENT, newestContent(OPEN_KEY))

        background.stopHolding()
        settle()
        assertEquals("$TYPED_CONTENT, and more", storedContent(OPEN_KEY))
        assertEquals("$TYPED_CONTENT, and more", editor().plainTextContent)
    }

    @Test
    fun aCheckboxTappedAfterTheCopyIsStoredInsteadOfTheCopy() {
        openNotes(openContent = "- [ ] Milk")
        val background = holdBackgroundSaves()
        editor().append(" and eggs")
        autosave().run()

        editor().text.getSpans(0, editor().length(), CheckableSpan::class.java).single().onClick(editor())
        idle()
        background.runNext()
        assertEquals("- [ ] Milk", newestContent(OPEN_KEY))

        background.stopHolding()
        settle()
        assertEquals("- [x] Milk and eggs", storedContent(OPEN_KEY))
    }

    @Test
    fun switchingNotesSavesTheTextToItsOwnNoteOnce() {
        openNotes()
        val saves = recordSaves(OPEN_KEY)
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()

        selectInList(OTHER_KEY)
        background.runNext()
        background.stopHolding()

        assertEquals("the late save changed the pane's note", OTHER_KEY, paneKey())
        editor().append(", typed after the switch")
        settle()
        assertEquals(TYPED_CONTENT, storedContent(OPEN_KEY))
        assertEquals("$OTHER_CONTENT, typed after the switch", storedContent(OTHER_KEY))
        assertEquals(listOf(TYPED_CONTENT), saves.contents.toList())
    }

    @Test
    fun aCopyOfANoteThePaneLeftDoesNotOverwriteALaterEdit() {
        openNotes()
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()

        selectInList(OTHER_KEY)
        val note = application.mBuckets.notes.getNewest(OPEN_KEY)
        note.content = NEWER_CONTENT
        note.save()
        background.runNext()

        assertEquals(NEWER_CONTENT, newestContent(OPEN_KEY))
    }

    @Test
    fun emptyingThePaneSavesTheTextOnce() {
        openNotes()
        val saves = recordSaves(OPEN_KEY)
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()

        // E.g. a tag without notes is picked in the sidebar.
        controller.get().showDetailPlaceholder()
        background.runNext()
        background.stopHolding()
        settle()

        assertNull(paneKey())
        assertEquals(TYPED_CONTENT, storedContent(OPEN_KEY))
        assertEquals(listOf(TYPED_CONTENT), saves.contents.toList())
    }

    @Test
    fun emptyingThePaneDuringASaveDoesNotEmptyTheNote() {
        openNotes()
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()

        whileASaveReadsTheNote(background) { controller.get().showDetailPlaceholder() }

        assertNull(paneKey())
        assertEquals(TYPED_CONTENT, newestContent(OPEN_KEY))
    }

    @Test
    fun aRemoteChangeShownDuringASaveIsNotOverwritten() {
        openNotes()
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()
        val changed: Note = application.mBuckets.notes.get(OPEN_KEY)
        changed.content = HEADING + TYPED_CONTENT
        changed.save()
        waitWithoutTheMainThread("the change is stored") { storedContent(OPEN_KEY) == HEADING + TYPED_CONTENT }

        whileASaveReadsTheNote(background) {
            pane().onNoteModifiedRemotely(application.mBuckets.notes.get(OPEN_KEY))
        }

        assertEquals(HEADING + TYPED_CONTENT, editor().plainTextContent)
        assertEquals(HEADING + TYPED_CONTENT, newestContent(OPEN_KEY))
    }

    @Test
    fun aRemoteChangeStoredAfterTheCopyIsNotOverwritten() {
        openNotes()
        markSynced(OPEN_KEY)
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()

        // Simperium has stored the merged note, and the editor hasn't heard of it.
        applyRemoteHeading(OPEN_KEY)
        background.runNext()
        waitWithoutTheMainThread("the background save is stored") {
            application.mBuckets.notes.getUnstored(OPEN_KEY) == null
        }
        assertEquals(HEADING + TYPED_CONTENT, storedContent(OPEN_KEY))

        background.stopHolding()
        settle()
        assertEquals(HEADING + TYPED_CONTENT, storedContent(OPEN_KEY))
        assertEquals(HEADING + TYPED_CONTENT, editor().plainTextContent)
    }

    @Test
    fun aRemoteChangeShownAfterTheCopyIsNotOverwritten() {
        openNotes()
        markSynced(OPEN_KEY)
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()

        applyRemoteHeading(OPEN_KEY)
        waitUntil("the pane shows the change") { editor().plainTextContent == HEADING + TYPED_CONTENT }
        background.runNext()

        assertEquals(HEADING + TYPED_CONTENT, newestContent(OPEN_KEY))
    }

    @Test
    fun textTypedWhileEditsBecomeANewNoteIsKept() {
        openNotes()
        // A paused but visible pane, as in multi-window mode before Android 10, still takes typing.
        controller.pause()
        idle()
        changeStoredNote(NEWER_CONTENT)
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()

        // The save has made the new note, and the pane is about to show the stored one.
        background.runNext()
        editor().append(", and more")
        background.stopHolding()
        settle()

        assertStoredNoteIsShownAndEditsAreInOneNewNote("$TYPED_CONTENT, and more")
    }

    @Test
    fun theChecklistShortcutLeavesTheTextWhileThePaneShowsThePreview() {
        openNotes()
        val preview = WebView(controller.get()).apply { visibility = View.VISIBLE }
        ReflectionHelpers.setField(pane(), "mMarkdown", preview)
        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
        val press = KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_C, 0, meta)

        controller.get().onKeyUp(KeyEvent.KEYCODE_C, press)

        assertEquals(OPEN_CONTENT, editor().plainTextContent)
    }

    @Test
    fun aMarkdownSwitchAloneWhileEditsBecomeANewNoteIsKeptThere() {
        openNotes()
        controller.pause()
        idle()
        changeStoredNote(NEWER_CONTENT)
        val background = holdBackgroundSaves()
        editor().setText(TYPED_CONTENT)
        autosave().run()

        // The save has made the new note, and the pane is about to show the stored one.
        background.runNext()
        // The preview's style sheet, which the pane only loads with a WebView.
        ReflectionHelpers.setField(pane(), "mCss", "")
        ReflectionHelpers.callInstanceMethod<Unit>(
            pane(),
            "setMarkdown",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        background.stopHolding()
        settle()

        assertStoredNoteIsShownAndEditsAreInOneNewNote(TYPED_CONTENT)
        val newNote = storedNotes().single { it.content == TYPED_CONTENT }
        assertTrue("the new note has the switch", newNote.isMarkdownEnabled)
        assertFalse("the stored note got it", application.mBuckets.notes.get(OPEN_KEY).isMarkdownEnabled)
    }

    @Test
    fun aResumedPaneKeepsTypingThatSkippedTheStoredNoteInTheSameNewNote() {
        openNotes()

        resumeIntoConflict(typedBeforeStoredNoteShows = ", and more")
        assertEquals("$TYPED_CONTENT, and more", editor().plainTextContent)
        settle()

        assertStoredNoteIsShownAndEditsAreInOneNewNote("$TYPED_CONTENT, and more")
    }

    @Test
    fun aPausedPaneThatSkippedTheStoredNoteKeepsItsTypingInOneNewNoteOnceResumed() {
        openNotes()
        controller.pause()
        idle()
        changeStoredNote(NEWER_CONTENT)
        val background = holdBackgroundSaves()
        var typed = TYPED_CONTENT
        editor().setText(typed)

        // Each autosave keeps the typing aside, and more typing comes before the pane shows the stored note.
        repeat(3) { round ->
            autosave().run()
            background.runNext()
            typed += ", round $round"
            editor().setText(typed)
            idle()
        }
        assertEquals(typed, editor().plainTextContent)

        // The autosave after the resume runs before the pane has read the stored note.
        val noteLoad = holdNoteLoads()
        controller.resume()
        autosave().run()
        background.stopHolding()
        noteLoad.complete(Unit)
        settle()

        assertStoredNoteIsShownAndEditsAreInOneNewNote(typed)
    }

    @Test
    fun aSaveBeforeAResumedPaneHasReadTheStoredNoteDoesNotOverwriteIt() {
        openNotes()
        controller.pause()
        idle()
        changeStoredNote(NEWER_CONTENT)
        editor().setText(TYPED_CONTENT)
        val noteLoad = holdNoteLoads()
        controller.resume()

        pane().saveNoteNow()
        assertEquals(NEWER_CONTENT, newestContent(OPEN_KEY))

        noteLoad.complete(Unit)
        settle()
        assertStoredNoteIsShownAndEditsAreInOneNewNote(TYPED_CONTENT)
    }

    @Test
    fun aRemoteChangeDuringAConflictMergesWithTheStoredNoteOnly() {
        openNotes()
        markSynced(OPEN_KEY)
        resumeIntoConflict(typedBeforeStoredNoteShows = ", and more")

        applyRemoteHeading(OPEN_KEY)
        assertEquals(HEADING + NEWER_CONTENT, storedContent(OPEN_KEY))
        settle()

        assertStoredNoteIsShownAndEditsAreInOneNewNote("$TYPED_CONTENT, and more", HEADING + NEWER_CONTENT)
    }

    @Test
    fun historyDuringAConflictOpensOnTheStoredNote() {
        openNotes()
        markSynced(OPEN_KEY, version = 2)
        resumeIntoConflict(typedBeforeStoredNoteShows = ", and more")

        pane().showHistory()

        // Restore saves over the note the sheet was opened for.
        assertEquals(NEWER_CONTENT, editor().plainTextContent)
        idle()
        pane().onHistoryCancelClicked()
        settle()
        assertStoredNoteIsShownAndEditsAreInOneNewNote("$TYPED_CONTENT, and more")
    }

    @Test
    fun aNoteDeletedDuringAConflictLeavesOneNewNote() {
        openNotes()
        resumeIntoConflict(typedBeforeStoredNoteShows = ", and more")
        application.mBuckets.notes.get(OPEN_KEY).delete()
        waitWithoutTheMainThread("the note is deleted") { storedContent(OPEN_KEY) == null }

        // What the host does when the note is deleted elsewhere.
        pane().leaveRemovedNote()
        controller.get().showDetailPlaceholder()
        settle()

        assertEquals(listOf(OTHER_CONTENT, "$TYPED_CONTENT, and more").sorted(), storedContents().sorted())
    }

    @Test
    fun aCheckboxTappedBeforeThePaneEmptiesIsStored() {
        openNotes(openContent = "- [ ] Milk")
        editor().text.getSpans(0, editor().length(), CheckableSpan::class.java).single().onClick(editor())
        idle()

        controller.get().showDetailPlaceholder()

        assertNull(paneKey())
        assertEquals("- [x] Milk", newestContent(OPEN_KEY))
    }

    @Test
    fun aCheckboxTapNotReportedBeforeThePaneEmptiesIsStored() {
        openNotes(openContent = "- [ ] Milk")

        // A tap changes the box at once, but the editor only hears of it from a message posted for later.
        editor().text.getSpans(0, editor().length(), CheckableSpan::class.java).single().isChecked = true
        controller.get().showDetailPlaceholder()

        assertEquals("- [x] Milk", newestContent(OPEN_KEY))
    }

    @Test
    fun aCheckboxTappedInANoteDeletedElsewhereIsSavedAsANewNote() {
        openNotes(openContent = "- [ ] Milk")
        editor().text.getSpans(0, editor().length(), CheckableSpan::class.java).single().onClick(editor())
        idle()
        application.mBuckets.notes.get(OPEN_KEY).delete()
        waitWithoutTheMainThread("the note is deleted") { storedContent(OPEN_KEY) == null }

        pane().leaveRemovedNote()
        controller.get().showDetailPlaceholder()
        settle()

        assertEquals(listOf("- [x] Milk", OTHER_CONTENT), storedContents().sorted())
    }

    @Test
    fun searchMatchesAreClearedOnTheMainThread() {
        openNotes()
        editor().setText(TYPED_CONTENT)
        val clearingThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val highlighter = mock<MatchOffsetHighlighter>()
        doAnswer {
            clearingThreads.add(Thread.currentThread())
            null
        }.whenever(highlighter).removeMatches()
        ReflectionHelpers.setField(pane(), "mHighlighter", highlighter)
        ReflectionHelpers.setField(pane(), "mMatchOffsets", "1 0 0 4")

        autosave().run()
        waitUntil("the matches are cleared") { clearingThreads.isNotEmpty() }

        assertEquals(listOf(Thread.currentThread()), clearingThreads.toList())
        assertNull(ReflectionHelpers.getField<String?>(pane(), "mMatchOffsets"))
    }

    private fun openNotes(openContent: String = OPEN_CONTENT) {
        saveNote(OPEN_KEY, openContent, minutesAgo = 1)
        saveNote(OTHER_KEY, OTHER_CONTENT, minutesAgo = 2)
        // Bucket.sync stores in the background, and the list only sees notes once they are stored.
        waitUntil("the notes are stored") {
            storedContent(OPEN_KEY) == openContent && storedContent(OTHER_KEY) == OTHER_CONTENT
        }
        settle()
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the pane shows the open note") {
            paneKey() == OPEN_KEY && editor().plainTextContent == openContent
        }
        settle()
    }

    // What a sync from another device, or another editor, leaves in the bucket while the pane is away.
    private fun changeStoredNote(content: String) {
        val note: Note = application.mBuckets.notes.get(OPEN_KEY)
        note.content = content
        note.save()
        waitUntil("the newer note is stored") { storedContent(OPEN_KEY) == content }
        settle()
    }

    /**
     * Types in the paused pane after its note changed elsewhere, and resumes it. The pane keeps the typing in a new
     * note, and would show the stored one next, but [typedBeforeStoredNoteShows] comes first.
     */
    private fun resumeIntoConflict(typedBeforeStoredNoteShows: String) {
        controller.pause()
        idle()
        changeStoredNote(NEWER_CONTENT)
        editor().setText(TYPED_CONTENT)
        val notes = application.mBuckets.notes
        val bucket: Bucket<Note> = spy(notes)
        val hasTyped = AtomicBoolean()
        doAnswer {
            if (!hasTyped.getAndSet(true)) {
                Handler(Looper.getMainLooper()).postAtFrontOfQueue { editor().append(typedBeforeStoredNoteShows) }
            }
            notes.newObject()
        }.whenever(bucket).newObject()
        bucketSpy = bucket
        ReflectionHelpers.setField(pane(), "mNotesBucket", bucket)

        controller.resume()
        waitUntil("the pane kept the typing aside") { editor().plainTextContent != TYPED_CONTENT }
    }

    private fun assertStoredNoteIsShownAndEditsAreInOneNewNote(edits: String, stored: String = NEWER_CONTENT) {
        assertEquals(stored, storedContent(OPEN_KEY))
        assertEquals(stored, editor().plainTextContent)
        assertEquals(listOf(stored, OTHER_CONTENT, edits).sorted(), storedContents().sorted())
    }

    /** From now on, the pane gets a note it reads only once the returned value is complete. */
    private fun holdNoteLoads(): CompletableDeferred<Unit> {
        val streams: NoteEditorStreams = ReflectionHelpers.getField(pane(), "mNoteEditorStreams")
        val repository: NotesRepository = ReflectionHelpers.getField(streams, "notesRepository")
        val mayLoad = CompletableDeferred<Unit>()
        val heldRepository = object : NotesRepository by repository {
            override suspend fun getNote(key: String): Note? {
                mayLoad.await()
                return repository.getNote(key)
            }
        }
        ReflectionHelpers.setField(streams, "notesRepository", heldRepository)
        return mayLoad
    }

    // The pane's autosave, which typing schedules. Run it to not wait for its delay.
    private fun autosave(): Runnable = ReflectionHelpers.getField(pane(), "mAutoSaveRunnable")

    /** From now on, the background part of the pane's autosaves only runs when the returned dispatcher is told to. */
    private fun holdBackgroundSaves(): HeldDispatcher {
        val streams: NoteEditorStreams = ReflectionHelpers.getField(pane(), "mNoteEditorStreams")
        return HeldDispatcher().also { ReflectionHelpers.setField(streams, "ioDispatcher", it) }
    }

    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = ConcurrentLinkedQueue<Runnable>()

        @Volatile
        private var isHolding = true

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (isHolding) held.add(block) else Dispatchers.IO.dispatch(context, block)
        }

        /** Runs the save held longest, in the background, and returns once it is done. The main thread does nothing. */
        fun runNext() {
            val save = held.remove()
            thread { save.run() }.join()
        }

        fun stopHolding() {
            isHolding = false
            while (held.isNotEmpty()) {
                runNext()
            }
        }
    }

    /**
     * Runs the save that [background] holds and, while it reads the stored note, [action] on the main thread. The read
     * goes on once the action is done or waits for the save.
     */
    private fun whileASaveReadsTheNote(background: HeldDispatcher, action: () -> Unit) {
        val notes = application.mBuckets.notes
        val readStarted = CountDownLatch(1)
        val readMayEnd = CountDownLatch(1)
        val bucket: Bucket<Note> = spy(notes)
        doAnswer {
            readStarted.countDown()
            readMayEnd.await()
            notes.get(OPEN_KEY)
        }.whenever(bucket).get(OPEN_KEY)
        ReflectionHelpers.setField(pane(), "mNotesBucket", bucket)

        val save = thread { background.runNext() }
        readStarted.await()
        val mainThread = Thread.currentThread()
        val isActionDone = AtomicBoolean()
        thread {
            while (!isActionDone.get() && mainThread.state != Thread.State.BLOCKED) {
                Thread.sleep(10)
            }
            readMayEnd.countDown()
        }
        action()
        isActionDone.set(true)
        save.join()
        ReflectionHelpers.setField(pane(), "mNotesBucket", notes)
        reset(bucket)
    }

    /** Records who reads the pane's live text from now on. */
    private fun recordTextReads(): TextReads {
        val reads = TextReads()
        val editor = editor()
        editor.setEditableFactory(object : Editable.Factory() {
            override fun newEditable(source: CharSequence): Editable = RecordedEditable(source, reads)
        })
        // The factory makes the text of the next setText().
        pane().setNote(OPEN_KEY)
        waitUntil("the note is shown again") { editor.text is RecordedEditable }
        settle()
        return reads
    }

    private class TextReads {
        val inBackground: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val spanQueriesOnMain = mutableListOf<Class<*>?>()
        var charactersOnMain = 0
            private set
        var spanPositionsOnMain = 0
            private set

        fun clear() {
            inBackground.clear()
            spanQueriesOnMain.clear()
            charactersOnMain = 0
            spanPositionsOnMain = 0
        }

        fun onRead(what: String, characters: Int = 0, spanPositions: Int = 0) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                charactersOnMain += characters
                spanPositionsOnMain += spanPositions
            } else {
                inBackground.add("$what on ${Thread.currentThread().name}")
            }
        }

        fun onSpanQuery(kind: Class<*>?) {
            onRead("getSpans")
            if (Looper.myLooper() == Looper.getMainLooper()) {
                spanQueriesOnMain.add(kind)
            }
        }
    }

    // The superclass constructor calls some of these before [reads] is set.
    private class RecordedEditable(source: CharSequence, private val reads: TextReads?) :
        SpannableStringBuilder(source) {
        override fun get(index: Int): Char {
            reads?.onRead("get", characters = 1)
            return super.get(index)
        }

        override fun getChars(start: Int, end: Int, dest: CharArray?, destoff: Int) {
            reads?.onRead("getChars", characters = end - start)
            super.getChars(start, end, dest, destoff)
        }

        override fun toString(): String {
            reads?.onRead("toString", characters = length)
            return super.toString()
        }

        override fun <T> getSpans(queryStart: Int, queryEnd: Int, kind: Class<T>?): Array<T> {
            reads?.onSpanQuery(kind)
            return super.getSpans(queryStart, queryEnd, kind)
        }

        override fun getSpanStart(what: Any?): Int {
            reads?.onRead("getSpanStart", spanPositions = 1)
            return super.getSpanStart(what)
        }

        override fun getSpanEnd(what: Any?): Int {
            reads?.onRead("getSpanEnd", spanPositions = 1)
            return super.getSpanEnd(what)
        }
    }

    private fun recordSaves(key: String): SavedContents = SavedContents(key).also {
        savedContents = it
        application.mBuckets.notes.addOnSaveObjectListener(it)
    }

    /** The content of every save of [key] that the bucket stored. */
    private class SavedContents(private val key: String) : Bucket.OnSaveObjectListener<Note> {
        val contents: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun onSaveObject(bucket: Bucket<Note>?, note: Note?) {
            if (note?.simperiumKey == key) {
                contents.add(note.content)
            }
        }
    }

    // What the first sync of a note leaves behind: its stored copy is the server's first version.
    private fun markSynced(key: String, version: Int = 1) {
        val bucket = application.mBuckets.notes
        val synced = JSONObject(bucket.get(key).properties.toString())
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore")
            .saveGhost(bucket, Ghost(key, version, synced))
    }

    // Another device put HEADING above the text. Returns once Simperium has stored the merged note.
    private fun applyRemoteHeading(key: String) {
        val from = JSONObject().put(Note.CONTENT_PROPERTY, OPEN_CONTENT)
        val to = JSONObject().put(Note.CONTENT_PROPERTY, HEADING + OPEN_CONTENT)
        val patch = JSONDiff.diff(from, to).getJSONObject(JSONDiff.DIFF_VALUE_KEY)
        application.mBuckets.notes.applyRemoteChange(
            RemoteChange(
                "another-device",
                key,
                JSONArray(listOf("change-id")),
                "change-version",
                1,
                2,
                RemoteChange.OPERATION_MODIFY,
                patch,
            )
        )
    }

    private fun selectInList(key: String) {
        val rows = noteListFragment().mNotesAdapter.currentList
        val position = rows.indexOfFirst { it.item.simperiumKey == key }
        noteListFragment().onNoteClick(rows[position].item, position)
        waitUntil("the pane shows $key") {
            paneKey() == key && !ReflectionHelpers.getField<Boolean>(pane(), "mIsLoadingNote")
        }
    }

    private fun saveNote(key: String, content: String, minutesAgo: Int) {
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = content
        note.creationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -minutesAgo) }
        note.modificationDate = note.creationDate
        note.save()
    }

    private fun noteListFragment(): NoteListFragment = controller.get().getNoteListFragment()

    private fun pane(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun editor(): SimplenoteEditText = ReflectionHelpers.getField(pane(), "mContentEditText")

    private fun paneKey(): String? = ReflectionHelpers.getField<Note?>(pane(), "mNote")?.simperiumKey

    // The newest save, which the bucket may still be storing.
    private fun newestContent(key: String): String = application.mBuckets.notes.getNewest(key).content

    // Null until the bucket's background store has written the note.
    private fun storedContent(key: String): String? =
        runCatching { application.mBuckets.notes.get(key).content }.getOrNull()

    private fun storedContents(): List<String> = storedNotes().map { it.content }

    private fun storedNotes(): List<Note> = application.mBuckets.notes.allObjects().use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(cursor.getObject())
            }
        }
    }

    // Lets the list query, a selection it triggers, the pane's note load and a pending autosave run.
    private fun settle() = RobolectricTestSync.settle(SETTLE_TIME)

    private fun waitUntil(what: String, condition: () -> Boolean) = waitFor(what, ::idle, condition)

    private fun waitWithoutTheMainThread(what: String, condition: () -> Boolean) = waitFor(what, {}, condition)

    private fun waitFor(what: String, beforeEachCheck: () -> Unit, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            beforeEachCheck()
            if (condition()) {
                return
            }

            Thread.sleep(20)
        }

        throw AssertionError("Timed out waiting until $what")
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private val SETTLE_TIME = Duration.ofMillis(12_500)
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val CHECKLIST_ITEMS = 1_000
        private const val OPEN_KEY = "tablet-pane-open-note"
        private const val OTHER_KEY = "tablet-pane-other-note"
        private const val OPEN_CONTENT = "Open note"
        private const val OTHER_CONTENT = "Other note"
        private const val HEADING = "Heading from another device\n"
        private const val TYPED_CONTENT = "Open note, typed in the pane"
        private const val NEWER_CONTENT = "Open note, changed after the copy"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
