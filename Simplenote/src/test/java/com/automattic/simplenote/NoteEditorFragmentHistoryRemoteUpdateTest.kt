package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.widget.EditText
import android.widget.SeekBar
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

/**
 * While the history sheet shows an older revision in the editor, a remote update of the note must not
 * take the revision as a local edit, and must not save it. Cancel and a dismiss then show the update;
 * Restore still saves the revision. The production Simplenote application runs, because the editor loads
 * its note from the application's notes bucket. Simperium's arrival of the update is simulated in the order
 * Simperium runs it: the fragment's before-update callback, the store, then the remote-change callback with
 * the stored note. Applying a held update must not save the held copy over newer content. Robolectric's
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

        val fragment = editorFragment()
        sheet = ReflectionHelpers.getField(fragment, "mHistoryBottomSheet")
        sheet.show(fragment.parentFragmentManager, ReflectionHelpers.getField<Note>(fragment, "mNote"))
        val olderRevision = Note(NOTE_KEY).apply {
            content = REVISION
            modificationDate = Calendar.getInstance()
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress = 0
        idle()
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
        waitUntil("the newer text is stored") { storedContent() == NEWER }

        editorFragment().onHistoryCancelClicked()
        idle()

        assertEquals(NEWER, editor()!!.text.toString())
        assertEquals(NEWER, settledStoredContent())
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

    private fun deliverRemoteUpdate(): Note {
        val fragment = editorFragment()
        val incoming: Note = application.mBuckets.notes.get(NOTE_KEY)
        incoming.content = REMOTE

        // Simperium asks the open editor for local changes, stores the note, then reports the stored note.
        fragment.onBeforeUpdateObject(application.mBuckets.notes, incoming)
        val merged = incoming.content
        incoming.save()
        waitUntil("the update is stored") { storedContent() == merged }
        fragment.onNoteModifiedRemotely(application.mBuckets.notes.get(NOTE_KEY))
        idle()
        return incoming
    }

    private fun storedContent(): String = application.mBuckets.notes.get(NOTE_KEY).content

    // Runs the editor's pending autosave, then lets the bucket's background store finish.
    private fun settledStoredContent(): String {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        Thread.sleep(500)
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
