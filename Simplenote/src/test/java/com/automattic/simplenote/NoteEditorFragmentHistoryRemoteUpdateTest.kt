package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.widget.EditText
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.repositories.RevisionsResult
import com.simperium.client.Bucket
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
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

/**
 * While the history sheet shows an older revision in the editor, a remote update of the note must not
 * take the revision as a local edit, and must not save it. Cancel and a dismiss then show the update;
 * Restore still saves the revision. The production Simplenote application runs, because the editor loads
 * its note from the application's notes bucket. Simperium's arrival of the update is simulated in the order
 * Simperium runs it: the fragment's before-update callback, the store, then the remote-change callback with
 * the stored note. Applying a held update must not save the held copy over newer content. The sheet stays open,
 * with its dialog hidden, while the host activity is stopped, and the same holds then. Robolectric's
 * Bouncy Castle refuses version 1 BKS key stores unless told otherwise, and the Simperium client loads one
 * for its pinned certificates when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorFragmentHistoryRemoteUpdateTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>
    private lateinit var sheet: HistoryBottomSheetDialog

    @Before
    fun openNoteAndPreviewAnOlderRevision() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = SAVED
        note.save()

        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntil("the editor shows the note") { editor()?.text?.toString() == SAVED }

        openOlderRevision()
        assertEquals(REVISION, editor()!!.text.toString())
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun remoteUpdateKeepsItsContentAndDoesNotSaveTheRevision() {
        val incoming = deliverRemoteUpdate()

        assertEquals(REMOTE, incoming.content)
        assertEquals(REVISION, editor()!!.text.toString())
        assertEquals(REMOTE, settledStoredContent())
    }

    @Test
    fun cancelAfterARemoteUpdateShowsTheUpdate() {
        deliverRemoteUpdate()

        editorFragment().onHistoryCancelClicked()
        idle()

        assertEquals(REMOTE, editor()!!.text.toString())
        waitUntil("the update is saved") { storedContent() == REMOTE }
    }

    @Test
    fun cancelAfterTheNoteWasSavedAgainShowsTheStoredNoteAndKeepsIt() {
        deliverRemoteUpdate()
        // Another editor of the same note saves newer text while the update is held.
        val newer: Note = application.mBuckets.notes.get(NOTE_KEY)
        newer.content = NEWER
        newer.save()
        waitUntil("the newer text is stored") { isStored(NEWER) }

        val rereadNotes = spyOnNotesReadByTheEditor()

        editorFragment().onHistoryCancelClicked()
        idle()
        // The held update is applied by reading the stored note, which the editor shows and never saves.
        val rereadNote = rereadNotes.first()

        assertEquals(NEWER, editor()!!.text.toString())
        assertEquals(NEWER, settledStoredContent())
        verify(rereadNote, never()).save()
    }

    @Test
    fun syncArrivingWhileCancelRereadsTheNoteKeepsItsContent() {
        deliverRemoteUpdate()
        val notes = application.mBuckets.notes
        val second: Note = notes.get(NOTE_KEY)
        second.content = SECOND_REMOTE
        // Another remote change reaches Simperium's before-update hook while Cancel reads the held update back.
        val bucket: Bucket<Note> = spy(notes)
        doAnswer {
            editorFragment().onBeforeUpdateObject(notes, second)
            notes.get(NOTE_KEY)
        }.whenever(bucket).get(NOTE_KEY)
        ReflectionHelpers.setField(editorFragment(), "mNotesBucket", bucket)

        editorFragment().onHistoryCancelClicked()
        idle()

        // The editor still held the revision during the read, so the incoming note must not take it.
        assertEquals(SECOND_REMOTE, second.content)
    }

    @Test
    fun dismissAfterARemoteUpdateShowsTheUpdate() {
        deliverRemoteUpdate()

        sheet.requireDialog().dismiss()
        idle()

        assertEquals(REMOTE, editor()!!.text.toString())
    }

    @Test
    fun restoreAfterARemoteUpdateSavesTheRevision() {
        deliverRemoteUpdate()

        editorFragment().onHistoryRestoreClicked()

        assertEquals(REVISION, editor()!!.text.toString())
        waitUntil("the restored revision is saved") { storedContent() == REVISION }
    }

    @Test
    fun remoteUpdateWhileTheHostIsStoppedKeepsItsContentAndCancelShowsIt() {
        stopHost()
        assertFalse("the stopped host hides the sheet's dialog", sheet.requireDialog().isShowing)

        val incoming = deliverRemoteUpdate()

        assertEquals(REMOTE, incoming.content)
        assertEquals(REVISION, editor()!!.text.toString())
        assertEquals(REMOTE, settledStoredContent())

        controller.restart().resume()
        idle()
        editorFragment().onHistoryCancelClicked()
        idle()

        assertEquals(REMOTE, editor()!!.text.toString())
        assertEquals(REMOTE, settledStoredContent())
    }

    @Test
    fun remoteChangeReportedWhileTheHostIsStoppedIsHeldUntilDismiss() {
        stopHost()
        // Stored by Simperium without asking the editor, e.g. once the editor's before-update listener is gone.
        val incoming: Note = application.mBuckets.notes.get(NOTE_KEY)
        incoming.content = REMOTE
        incoming.save()
        waitUntil("the update is stored") { storedContent() == REMOTE }

        editorFragment().onNoteModifiedRemotely(application.mBuckets.notes.get(NOTE_KEY))
        idle()

        assertEquals(REVISION, editor()!!.text.toString())
        controller.restart().resume()
        idle()
        sheet.requireDialog().dismiss()
        idle()
        assertEquals(REMOTE, editor()!!.text.toString())
        assertEquals(REMOTE, settledStoredContent())
    }

    @Test
    fun stoppingTheHostSavesNothingUntilTheSheetCloses() {
        // The autosave onPause posts runs after the host stops when the system stops it right away.
        controller.pause().stop()

        assertEquals(SAVED, settledStoredContent())

        // A host closing the sheet itself skips the sheet's dismiss callback. Editing is saved again.
        controller.restart().resume()
        idle()
        sheet.dismiss()
        idle()
        editor()!!.setText(TYPED)
        assertEquals(TYPED, settledStoredContent())
    }

    @Test
    fun cancelAfterAShorterRevisionPutsTheTextBackWhereItWas() {
        editorFragment().onHistoryCancelClicked()
        idle()
        editor()!!.setText((1..400).joinToString("\n") { "Line $it" })
        settledStoredContent()
        val scroll = controller.get().findViewById<NestedScrollView>(R.id.note_editor)
        waitUntil("the text is laid out") { scroll.getChildAt(0).height > scroll.height + 500 }
        scroll.scrollTo(0, 500)

        openOlderRevision()
        assertEquals(0, scroll.scrollY)
        editorFragment().onHistoryCancelClicked()
        idle()

        assertEquals(500, scroll.scrollY)
    }

    @Test
    fun savesAskedForWhileAnOlderVersionShowsStoreNothing() {
        editorFragment().saveNoteNow()
        assertEquals(SAVED, settledStoredContent())

        controller.pause()
        idle()

        assertEquals(SAVED, settledStoredContent())
    }

    @Test
    fun undoAfterCancelDoesNotBringTheRevisionBack() {
        editorFragment().onHistoryCancelClicked()
        idle()
        assertEquals(SAVED, editor()!!.text.toString())

        editorFragment().undo()
        idle()

        assertEquals(SAVED, editor()!!.text.toString())
        assertEquals(SAVED, settledStoredContent())
    }

    @Test
    fun cancelTappedWhileTheHostIsStoppedIsAppliedOnReturn() {
        stopHost()

        HistorySheetRobot(sheet).tapCancel()
        idle()

        assertEquals("nothing happens while away", REVISION, editor()!!.text.toString())
        assertEquals(SAVED, settledStoredContent())
        controller.restart().resume()
        idle()
        assertEquals(SAVED, editor()!!.text.toString())
        assertEquals(SAVED, settledStoredContent())
    }

    @Test
    fun restoreTappedWhileTheHostIsStoppedIsAppliedOnReturn() {
        stopHost()

        HistorySheetRobot(sheet).tapRestore()
        idle()

        assertEquals("nothing is stored while away", SAVED, settledStoredContent())
        controller.restart().resume()
        idle()
        assertEquals(REVISION, editor()!!.text.toString())
        waitUntil("the restored revision is saved") { storedContent() == REVISION }
    }

    @Test
    fun editsKeptInAnotherNoteDoNotReplaceTheRevisionShown() {
        ReflectionHelpers.setField(editorFragment(), "mKeptEditsKey", "history-kept-edits-note")
        val notesBefore = noteCount()

        val incoming = deliverRemoteUpdate()

        assertEquals(REVISION, editor()!!.text.toString())
        assertEquals(REMOTE, incoming.content)
        assertEquals(REMOTE, settledStoredContent())
        assertEquals(notesBefore, noteCount())
    }

    private fun noteCount(): Int = application.mBuckets.notes.allObjects().use { it.count }

    private fun openOlderRevision() {
        val fragment = editorFragment()
        sheet = HistoryBottomSheetDialog()
        sheet.show(fragment.parentFragmentManager, ReflectionHelpers.getField<Note>(fragment, "mNote"))
        val olderRevision = Note(NOTE_KEY).apply {
            content = REVISION
            modificationDate = Calendar.getInstance()
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        HistorySheetRobot(sheet).moveTo(0)
        idle()
    }

    // Stops the host the way the system does: the autosave onPause posts runs before the stop.
    private fun stopHost() {
        controller.pause()
        idle()
        controller.stop()
        idle()
    }

    // Lets the editor read the open note through a bucket that records each note it returns.
    private fun spyOnNotesReadByTheEditor(): List<Note> {
        val notes = application.mBuckets.notes
        val readNotes = mutableListOf<Note>()
        val bucket: Bucket<Note> = spy(notes)
        doAnswer { spy(notes.get(NOTE_KEY)).also { readNotes += it } }.whenever(bucket).get(NOTE_KEY)
        ReflectionHelpers.setField(editorFragment(), "mNotesBucket", bucket)
        return readNotes
    }

    private fun deliverRemoteUpdate(): Note {
        val fragment = editorFragment()
        val incoming: Note = application.mBuckets.notes.get(NOTE_KEY)
        incoming.content = REMOTE

        // Simperium asks the open editor for local changes, stores the note, then reports the stored note.
        fragment.onBeforeUpdateObject(application.mBuckets.notes, incoming)
        val merged = incoming.content
        incoming.save()
        waitUntil("the update is stored") { isStored(merged) }
        fragment.onNoteModifiedRemotely(application.mBuckets.notes.get(NOTE_KEY))
        idle()
        return incoming
    }

    private fun storedContent(): String = application.mBuckets.notes.get(NOTE_KEY).content

    // The bucket reports a save shortly after storing it. Until then the editor gets its own copy of that save.
    private fun isStored(content: String): Boolean =
        storedContent() == content && application.mBuckets.notes.getUnstored(NOTE_KEY) == null

    // Runs the editor's pending autosave, then lets the bucket's background store finish.
    private fun settledStoredContent(): String {
        RobolectricTestSync.settle(Duration.ofSeconds(5))
        return storedContent()
    }

    private fun editor(): EditText? = controller.get().supportFragmentManager.fragments
        .filterIsInstance<NoteEditorFragment>()
        .singleOrNull { it.view != null }
        ?.requireView()
        ?.findViewById(R.id.note_content)

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun waitUntil(what: String, condition: () -> Boolean) {
        // The editor loads and saves its note on a background thread and reports back on the main thread.
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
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
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "history-remote-update-test-note"
        private const val SAVED = "Saved before history opened"
        private const val REVISION = "An older revision"
        private const val REMOTE = "Edited on another device"
        private const val NEWER = "Saved after the update"
        private const val TYPED = "Typed after the sheet closed"
        private const val SECOND_REMOTE = "Edited again on another device"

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
