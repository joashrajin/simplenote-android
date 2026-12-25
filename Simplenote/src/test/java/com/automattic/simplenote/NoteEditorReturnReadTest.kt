package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.widget.EditText
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NotesRepository
import com.simperium.client.Bucket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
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
import kotlin.concurrent.thread

/**
 * An editor that comes back reads its note to show what changed while it was away. What happens before that read is
 * shown must be neither lost nor undone. The production Simplenote application runs, because the editor loads its note
 * from the application's notes bucket. Robolectric's Bouncy Castle refuses version 1 BKS key stores unless told
 * otherwise, and the Simperium client loads one for its pinned certificates when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorReturnReadTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>
    private lateinit var reads: HeldReads

    @Before
    fun openNote() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = notes().newObject(NOTE_KEY)
        note.content = TEXT
        note.modificationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -1) }
        note.save()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntil("the editor shows the note") { editText().text.toString() == TEXT }
        settle()
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun aSaveStoredRightAfterTheCheckDoesNotUndoTheTyping() {
        leaveAndChange { it.tags = listOf("office") }
        var isArmed = false
        var save: Thread? = null
        val bucket: Bucket<Note> = spy(notes())
        doAnswer {
            // The check of the stored note asks the bucket whether the note was deleted, and shows it next.
            val isAsked = isArmed && Looper.myLooper() == Looper.getMainLooper() &&
                Throwable().stackTrace.any { frame -> frame.methodName == "hasDeleted" }
            if (isAsked) {
                isArmed = false
                save = storeInBackground()
            }
            it.callRealMethod()
        }.whenever(bucket).schema
        ReflectionHelpers.setField(editorFragment(), "mNotesBucket", bucket)
        comeBack()
        editText().append(" typed")

        isArmed = true
        reads.answer()
        idle()
        checkNotNull(save) { "no save came between the check and the note shown" }.join(10_000)
        settle()
        editText().append(" more")
        editorFragment().saveNoteNow()
        settle()

        assertTrue(allContents().toString(), allContents().any { "typed" in it })
    }

    @Test
    fun anEarlierReadDoesNotEndTheCheckOfALaterReturn() {
        leaveAndChange { }
        comeBack()
        leaveAndChange { it.content = "Changed elsewhere" }
        controller.restart().resume()
        waitUntil("the second read waits") { reads.held.size == 2 }

        reads.held.first().complete(Unit)
        idle()
        editText().append(" typed")
        editorFragment().saveNoteNow()
        reads.answer()
        settle()

        assertTrue(allContents().toString(), allContents().any { "Changed elsewhere" in it })
        assertTrue(allContents().toString(), allContents().any { "typed" in it })
    }

    @Test
    fun aLogoutDuringTheReadStoresNothing() {
        leaveAndChange { it.content = "Changed elsewhere" }
        comeBack()
        editText().append(" typed")

        notes().reset()
        idle()
        reads.answer()
        settle()

        assertEquals(emptyList<String>(), allContents())
    }

    @Test
    fun typingIntoAPausedEditorThatDroppedItsReadKeepsBothTexts() {
        pauseBeforeTheReadAnswers()

        // As in multi-window, where a paused editor can still be typed in.
        editText().append(" typed")
        controller.stop()
        settle()

        assertEquals(listOf("Changed elsewhere", "$TEXT typed"), allContents().sorted())
    }

    @Test
    fun aReadDroppedWhilePausedIsShownOnTheNextReturnWithoutACopy() {
        pauseBeforeTheReadAnswers()

        controller.resume()
        settle()

        assertEquals("Changed elsewhere", editText().text.toString())
        assertEquals(listOf("Changed elsewhere"), allContents())
    }

    @Test
    fun typingAfterTheNextReturnIsSavedToTheSameNote() {
        pauseBeforeTheReadAnswers()
        controller.resume()
        settle()

        editText().append(" typed")
        editorFragment().saveNoteNow()
        settle()

        assertEquals(listOf("Changed elsewhere typed"), allContents())
    }

    /** The editor is paused again before its read on return answers, and so does not show it. */
    private fun pauseBeforeTheReadAnswers() {
        leaveAndChange { it.content = "Changed elsewhere" }
        comeBack()
        controller.pause()
        reads.answer()
        settle()
        assertEquals("the read is dropped", TEXT, editText().text.toString())
    }

    /**
     * Leaves the editor and changes the note. From the first time on, the editor's reads wait to be answered, and it
     * hears of no changes, as if it had been away while they were made.
     */
    private fun leaveAndChange(change: (Note) -> Unit) {
        controller.pause()
        idle()
        controller.stop()

        val note = notes().getNewest(NOTE_KEY)
        val before = note.properties.toString()
        change(note)
        if (note.properties.toString() != before) {
            note.save()
            waitUntil("the change is stored") { stored() == note.properties.toString() }
        }

        if (!::reads.isInitialized) {
            val fragment = editorFragment()
            ReflectionHelpers.getField<NoteEditorStreams>(fragment, "mNoteEditorStreams").stopChangeCollection()
            reads = HeldReads(fragment.notesRepository)
            val streams = NoteEditorStreams(reads, fragment.lifecycleScope)
            ReflectionHelpers.setField(fragment, "mNoteEditorStreams", streams)
        }
    }

    private fun comeBack() {
        controller.restart().resume()
        waitUntil("the read waits") { reads.held.isNotEmpty() }
    }

    /** As the autosave does: the copy of the editor is made here, and stored on another thread. */
    private fun storeInBackground(): Thread {
        val fragment = editorFragment()
        val copyForSave = NoteEditorFragment::class.java
            .getDeclaredMethod("copyForSave", java.lang.Boolean::class.java)
            .apply { isAccessible = true }
        val copy = checkNotNull(copyForSave.invoke(fragment, null))
        val storeCopy = NoteEditorFragment::class.java.getDeclaredMethod("storeCopy", copy.javaClass)
            .apply { isAccessible = true }
        // Waits here for the save, unless the save waits for what runs here.
        return thread { storeCopy.invoke(fragment, copy) }.also { it.join(500) }
    }

    private fun notes(): Bucket<Note> = application.mBuckets.notes

    private fun stored(): String = notes().get(NOTE_KEY).properties.toString()

    private fun allContents(): List<String> = notes().allObjects().use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getObject().content) }
    }

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun editText(): EditText = ReflectionHelpers.getField(editorFragment(), "mContentEditText")

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun settle() = RobolectricTestSync.settle(Duration.ofSeconds(3))

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (runCatching(condition).getOrDefault(false)) return
            Thread.sleep(10)
        }
        throw AssertionError("Timed out waiting until $what")
    }

    /** Reads the note as it is now, but answers only when told to. */
    private class HeldReads(private val real: NotesRepository) : NotesRepository by real {
        val held = ArrayList<CompletableDeferred<Unit>>()
        private var isHolding = true

        override suspend fun getNote(key: String): Note? {
            val note = real.getNote(key)
            if (isHolding) CompletableDeferred<Unit>().also(held::add).await()
            return note
        }

        override fun noteChanges(): Flow<NoteChange> = flow { awaitCancellation() }

        fun answer() {
            isHolding = false
            held.toList().forEach { it.complete(Unit) }
        }
    }

    companion object {
        private const val NOTE_KEY = "return-read-note"
        private const val TEXT = "Note"
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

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
