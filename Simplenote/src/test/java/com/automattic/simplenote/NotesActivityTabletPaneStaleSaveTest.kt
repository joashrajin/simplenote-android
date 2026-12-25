package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.widget.EditText
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.RemoteChange
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/**
 * The two-pane editor keeps its note and text while NotesActivity is in the background, and stops hearing of
 * changes to the note once anything saves. The note can still change meanwhile: an edit syncs from another device,
 * or a home-screen widget opens the note in NoteEditorActivity. The pane's next save on return must not write its
 * old text over the newer note, and the pane must show the newer note. The production Simplenote application
 * runs, because the editor loads its notes from the application's notes bucket. Robolectric's Bouncy Castle
 * refuses version 1 BKS key stores unless told otherwise, and the Simperium client loads one for its pinned
 * certificates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletPaneStaleSaveTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>
    private var editorController: ActivityController<NoteEditorActivity>? = null
    private var laggingStore: LaggingStore? = null

    @Before
    fun storeNotes() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        saveNote(OPEN_KEY, OPEN_CONTENT, minutesAgo = 1)
        saveNote(OTHER_KEY, OTHER_CONTENT, minutesAgo = 2)
        // Bucket.sync stores in the background, and the list only sees notes once they are stored.
        waitUntil("the notes are stored") {
            application.mBuckets.notes.count() == 2 &&
                storedContent(OPEN_KEY) == OPEN_CONTENT &&
                storedContent(OTHER_KEY) == OTHER_CONTENT
        }
        settle()
    }

    @After
    fun closeNotes() {
        laggingStore?.let { store ->
            store.catchUp()
            ReflectionHelpers.setField(application.mBuckets.notes, "mExecutor", store.original)
        }
        runCatching { editorController?.pause()?.stop()?.destroy() }
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun anEditSyncedWhileAwayIsShownAndNotOverwritten() {
        openNotes()

        awayFromNotes {
            // What a sync from another device leaves in the bucket.
            val note: Note = application.mBuckets.notes.get(OPEN_KEY)
            note.content = NEWER_CONTENT
            note.modificationDate = Calendar.getInstance()
            note.save()
            waitUntil("the newer note is stored") { storedContent(OPEN_KEY) == NEWER_CONTENT }
        }
        runAutosave()
        waitForLateSaves()

        assertEquals(NEWER_CONTENT, settledStoredContent(OPEN_KEY))
        assertEquals(OPEN_KEY, paneKey())
        assertEquals(NEWER_CONTENT, paneText())
    }

    @Test
    fun aWidgetEditorEditWhileAwayIsShownAndNotOverwritten() {
        openNotes()

        awayFromNotes {
            val widgetEditor = openWidgetEditor(OPEN_KEY)
            widgetEditor.setText(WIDGET_CONTENT)
            // Leaving the widget's editor saves its edit.
            editorController!!.pause().stop().destroy()
            editorController = null
            waitUntil("the widget edit is stored") { storedContent(OPEN_KEY) == WIDGET_CONTENT }
        }
        runAutosave()
        waitForLateSaves()

        assertEquals(WIDGET_CONTENT, settledStoredContent(OPEN_KEY))
        assertEquals(OPEN_KEY, paneKey())
        assertEquals(WIDGET_CONTENT, paneText())
    }

    @Test
    fun switchingNotesAfterReturningKeepsTheEditMadeWhileAway() {
        openNotes()

        awayFromNotes {
            val note: Note = application.mBuckets.notes.get(OPEN_KEY)
            note.content = NEWER_CONTENT
            note.save()
            waitUntil("the newer note is stored") { storedContent(OPEN_KEY) == NEWER_CONTENT }
        }
        selectInList(OTHER_KEY)
        waitForLateSaves()

        assertEquals(NEWER_CONTENT, settledStoredContent(OPEN_KEY))
        assertEquals(OTHER_CONTENT, paneText())
    }

    @Test
    fun editsMadeInThePausedPaneAfterAnEditElsewhereBecomeANewNote() {
        openNotes()
        // A paused but visible pane, as in multi-window mode before Android 10, still takes typing.
        controller.pause()
        idle()
        val note: Note = application.mBuckets.notes.get(OPEN_KEY)
        note.content = NEWER_CONTENT
        note.save()
        waitUntil("the newer note is stored") { storedContent(OPEN_KEY) == NEWER_CONTENT }
        settle()

        editor().setText(LOCAL_CONTENT)
        runAutosave()
        waitUntil("the local edit is stored as a new note") { storedNoteKeyWithContent(LOCAL_CONTENT) != null }
        settle()
        waitForLateSaves()

        assertEquals(NEWER_CONTENT, storedContent(OPEN_KEY))
        assertEquals(3, application.mBuckets.notes.count())
        assertEquals(NEWER_CONTENT, paneText())
        assertEquals(
            application.getString(R.string.note_edits_saved_as_new_note),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun typingSavedOnPauseSurvivesAResumeBeforeTheSaveIsStored() {
        openNotes()
        editor().setText(TYPED_CONTENT)
        val store = lagNotesStore()

        // The pause save is held, so the resumed pane still finds the stored copy from before it.
        awayFromNotes {}
        assertEquals(TYPED_CONTENT, paneText())

        store.catchUp()
        settle()
        assertEquals(TYPED_CONTENT, paneText())

        // The next keystroke saves the text the pane shows.
        editor().append("!")
        runAutosave()
        waitForLateSaves()
        assertEquals("$TYPED_CONTENT!", settledStoredContent(OPEN_KEY))
    }

    @Test
    fun aTagAddedWhileTheOwnSaveIsUnstoredKeepsTheTypedText() {
        openNotes()
        editor().setText(TYPED_CONTENT)
        val store = lagNotesStore()

        awayFromNotes {}
        // An autosave reads the stored copy while the pause save is still held, then a tag add saves the note.
        runAutosave()
        pane().onTagAdded(TAG)
        idle()

        store.catchUp()
        settle()
        waitForLateSaves()
        val stored: Note = application.mBuckets.notes.get(OPEN_KEY)
        assertEquals(TYPED_CONTENT, stored.content)
        assertTrue(stored.tags.contains(TAG))
        assertEquals(TYPED_CONTENT, paneText())
    }

    @Test
    fun anUnstoredWidgetEditMadeWhileAwayIsShownAndNotOverwritten() {
        openNotes()
        lateinit var store: LaggingStore

        awayFromNotes {
            store = lagNotesStore()
            val note: Note = application.mBuckets.notes.get(OPEN_KEY)
            note.content = WIDGET_CONTENT
            note.save()
        }
        assertEquals(WIDGET_CONTENT, paneText())

        // A whole-note save from the pane must not write its old text over the edit.
        pane().onTagAdded(TAG)
        runAutosave()
        store.catchUp()
        waitForLateSaves()

        assertEquals(WIDGET_CONTENT, settledStoredContent(OPEN_KEY))
        assertEquals(WIDGET_CONTENT, paneText())
    }

    @Test
    fun aRemoteChangeThatArrivesBeforeTheOwnSaveIsStoredIsKept() {
        markSynced(OPEN_KEY, version = 1)
        openNotes()
        editor().setText(TYPED_CONTENT)
        val store = lagNotesStore()
        runAutosave()

        applyRemoteTag(OPEN_KEY, TAG, sourceVersion = 1)
        settle()
        store.catchUp()
        settle()
        waitForLateSaves()

        val stored: Note = application.mBuckets.notes.get(OPEN_KEY)
        assertEquals(TYPED_CONTENT, stored.content)
        assertEquals(listOf(TAG), stored.tags)
        assertEquals(TYPED_CONTENT, paneText())
    }

    @Test
    fun historyOpensOnceTheEditorsSaveSyncedAsTheSecondVersion() {
        markSynced(OPEN_KEY, version = 1)
        openNotes()
        editor().setText(TYPED_CONTENT)
        runAutosave()
        waitUntil("the typing is stored") { storedContent(OPEN_KEY) == TYPED_CONTENT }

        // The server accepts the save.
        application.mBuckets.notes.acknowledgeChange(
            remoteChange(OPEN_KEY, sourceVersion = 1, JSONObject()),
            null
        )
        pane().showHistory()
        idle()

        assertEquals(null, ShadowToast.getTextOfLatestToast())
        assertTrue(pane().parentFragmentManager.fragments.any { it is HistoryBottomSheetDialog })
    }

    @Test
    fun aPausedPaneKeepsHearingOfRemoteChanges() {
        markSynced(OPEN_KEY, version = 1)
        openNotes()
        controller.pause()
        idle()

        // The pane saves the first change when it shows it, which has nothing to sync.
        applyRemoteTag(OPEN_KEY, "first", sourceVersion = 1)
        settle()
        applyRemoteTag(OPEN_KEY, "second", sourceVersion = 2)
        settle()

        assertEquals(listOf("second"), ReflectionHelpers.getField<Note>(pane(), "mNote").tags)
    }

    @Test
    fun markdownTurnedOnWhileTheReturningPaneReadsTheNoteStaysOn() {
        openNotes()
        val readGate = CompletableDeferred<Unit>()

        awayFromNotes {
            val note: Note = application.mBuckets.notes.get(OPEN_KEY)
            note.content = NEWER_CONTENT
            note.save()
            waitUntil("the newer note is stored") { storedContent(OPEN_KEY) == NEWER_CONTENT }
            holdReads(readGate)
        }
        // The preview's style sheet, which the pane only loads with a WebView.
        ReflectionHelpers.setField(pane(), "mCss", "")
        ReflectionHelpers.callInstanceMethod<Unit>(
            pane(),
            "setMarkdown",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true)
        )
        settle()
        readGate.complete(Unit)
        settle()
        runAutosave()
        waitForLateSaves()

        val stored: Note = application.mBuckets.notes.get(OPEN_KEY)
        assertEquals(NEWER_CONTENT, paneText())
        assertEquals(NEWER_CONTENT, stored.content)
        assertTrue(stored.isMarkdownEnabled)
    }

    // The pane's reads find the note as it is now, but only deliver it once [gate] opens.
    private fun holdReads(gate: CompletableDeferred<Unit>) {
        val repository = pane().notesRepository
        val heldRepository = object : NotesRepository by repository {
            override suspend fun getNote(key: String): Note? = repository.getNote(key).also { gate.await() }
        }
        ReflectionHelpers.setField(
            pane(),
            "mNoteEditorStreams",
            NoteEditorStreams(heldRepository, pane().lifecycleScope)
        )
    }

    // What the first sync of a note leaves behind: its stored copy is the server's at [version].
    private fun markSynced(key: String, version: Int) {
        val bucket = application.mBuckets.notes
        val synced = JSONObject(bucket.get(key).properties.toString())
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore")
            .saveGhost(bucket, Ghost(key, version, synced))
    }

    private fun applyRemoteTag(key: String, tag: String, sourceVersion: Int) {
        val replaceTags = JSONObject().put("o", "r").put("v", JSONArray(listOf(tag)))
        application.mBuckets.notes.applyRemoteChange(
            remoteChange(key, sourceVersion, JSONObject().put(Note.TAGS_PROPERTY, replaceTags))
        )
    }

    private fun remoteChange(key: String, sourceVersion: Int, patch: JSONObject) = RemoteChange(
        "another-device",
        key,
        JSONArray(listOf("change-id")),
        "change-version",
        sourceVersion,
        sourceVersion + 1,
        RemoteChange.OPERATION_MODIFY,
        patch
    )

    private fun openNotes() {
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the pane shows the open note") { paneKey() == OPEN_KEY && paneText() == OPEN_CONTENT }
        settle()
    }

    // NotesActivity goes to the background, the note changes, and NotesActivity comes back.
    private fun awayFromNotes(whileAway: () -> Unit) {
        // The pane's pause save runs before the activity stops, as it does on a device.
        controller.pause()
        idle()
        controller.stop()
        settle()
        whileAway()
        settle()
        controller.restart().resume()
        settle()
    }

    private fun openWidgetEditor(key: String): EditText {
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, key)
            .putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, true)
        val opened = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        editorController = opened
        val fragment = { opened.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single() }
        waitUntil("the widget's editor shows the note") {
            ReflectionHelpers.getField<EditText>(fragment(), "mContentEditText").text.toString() == OPEN_CONTENT
        }
        return ReflectionHelpers.getField(fragment(), "mContentEditText")
    }

    private fun selectInList(key: String) {
        val rows = noteListFragment().mNotesAdapter.currentList
        val position = rows.indexOfFirst { it.item.simperiumKey == key }
        noteListFragment().onNoteClick(rows[position].item, position)
        waitUntil("the pane shows $key") { paneKey() == key }
        settle()
    }

    // The pane's autosave, which typing schedules, runs now.
    private fun runAutosave() {
        ReflectionHelpers.getField<Runnable>(pane(), "mAutoSaveRunnable").run()
        settle()
    }

    // From now on the notes bucket stores nothing until the returned store catches up.
    private fun lagNotesStore(): LaggingStore {
        val bucket = application.mBuckets.notes
        val store = LaggingStore(ReflectionHelpers.getField(bucket, "mExecutor"))
        ReflectionHelpers.setField(bucket, "mExecutor", store)
        laggingStore = store
        return store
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

    private fun editor(): EditText = ReflectionHelpers.getField(pane(), "mContentEditText")

    private fun paneKey(): String? = ReflectionHelpers.getField<Note?>(pane(), "mNote")?.simperiumKey

    private fun paneText(): String = editor().text.toString()

    // Null until the bucket's background store has written the note.
    private fun storedContent(key: String): String? =
        runCatching { application.mBuckets.notes.get(key).content }.getOrNull()

    private fun storedNoteKeyWithContent(content: String): String? {
        val cursor = application.mBuckets.notes.allObjects()
        try {
            while (cursor.moveToNext()) {
                val note = cursor.getObject()
                if (note.content == content) {
                    return note.simperiumKey
                }
            }
        } finally {
            cursor.close()
        }
        return null
    }

    // Lets any pending save run, then lets the bucket's background store finish.
    private fun settledStoredContent(key: String): String? {
        settle()
        return storedContent(key)
    }

    // Lets the list query, a selection it triggers and the pane's note load run on their background threads.
    private fun settle() = RobolectricTestSync.settle(SETTLE_TIME)

    // Wait for any in-flight editor saves, coroutines, and bucket executor tasks to complete.
    private fun waitForLateSaves() = RobolectricTestSync.settle()

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) {
                return
            }

            Thread.sleep(2)
        }

        throw AssertionError("Timed out waiting until $what")
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    /**
     * Holds the notes bucket's background work, saves included, the way its executor lags when index and ghost work
     * pile up during a large sync. Bucket.get still reads the store, so it returns the copy from before a held save.
     */
    private class LaggingStore(val original: Executor) : Executor, RobolectricTestSync.Trackable {
        private val held = ArrayList<Runnable>()
        private val inFlight = AtomicInteger(0)
        private var isLagging = true

        override fun execute(task: Runnable) {
            val isHeld = synchronized(held) {
                if (isLagging) {
                    held.add(task)
                }
                isLagging
            }

            if (!isHeld) {
                inFlight.incrementAndGet()
                try {
                    original.execute {
                        try {
                            task.run()
                        } finally {
                            inFlight.decrementAndGet()
                        }
                    }
                } catch (t: Throwable) {
                    inFlight.decrementAndGet()
                    throw t
                }
            }
        }

        // Runs the held work in order on the calling thread, then hands new work to the executor again.
        fun catchUp() {
            val tasks = synchronized(held) {
                isLagging = false
                held.toList().also { held.clear() }
            }
            tasks.forEach { it.run() }
        }

        override fun hasActiveWork(): Boolean = inFlight.get() > 0 || RobolectricTestSync.isExecutorBusy(original)
    }

    companion object {
        private val SETTLE_TIME = Duration.ofMillis(12_500)
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val OPEN_KEY = "tablet-pane-open-note"
        private const val OTHER_KEY = "tablet-pane-other-note"
        private const val OPEN_CONTENT = "Open note"
        private const val OTHER_CONTENT = "Other note"
        private const val NEWER_CONTENT = "Open note, edited on another device"
        private const val WIDGET_CONTENT = "Open note, edited from a widget"
        private const val LOCAL_CONTENT = "Open note, edited in the paused pane"
        private const val TYPED_CONTENT = "Open note, typed in the pane before it paused"
        private const val TAG = "typed"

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
