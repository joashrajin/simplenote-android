package com.automattic.simplenote

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import android.view.View
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

/**
 * The history sheet shows an older revision in the editor and is not saved. When the system rebuilds NoteEditorActivity
 * with the sheet open, after the process was killed in the background or after a configuration change the activity
 * does not handle (dark mode), the sheet must close itself without a crash, the editor must show the stored note,
 * and History must open again. The production Simplenote application runs, because the editor loads its note from
 * the application's notes bucket. Robolectric's Bouncy Castle refuses version 1 BKS key stores unless told otherwise,
 * and the Simperium client loads one for its pinned certificates when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityHistoryRestoreTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun openNoteAndPreviewAnOlderRevision() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = SAVED
        note.save()
        waitUntil("the note is stored") { storedContent() == SAVED }

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup()
        waitUntil("the editor shows the note") { editor()?.text?.toString() == SAVED }

        val sheet = openHistory()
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
    fun returningAfterProcessDeathClosesTheSheetAndShowsTheStoredNote() {
        // The system saves the activity's state when it stops, then kills the process in the background.
        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent())
            .create(savedState).start().restoreInstanceState(savedState).postCreate(savedState).resume().visible()

        assertTheSheetClosedAndTheEditorShowsTheStoredNote()
    }

    @Test
    fun switchingDarkModeKeepsTheSheetAtTheSelectedRevisionAndCancelShowsTheStoredNote() {
        val activityBefore = controller.get()

        RuntimeEnvironment.setQualifiers("+night")
        controller.configurationChange(Configuration(application.resources.configuration))

        // NoteEditorActivity does not handle a uiMode change, so the system rebuilds it.
        assertNotSame(activityBefore, controller.get())
        waitUntil("the editor shows the selected revision") { editor()?.text?.toString() == REVISION }

        val recreatedSheet = controller.get().supportFragmentManager
            .findFragmentByTag(HistoryBottomSheetDialog.TAG) as? HistoryBottomSheetDialog
        assertNotNull(recreatedSheet)
        assertTrue("History sheet should stay showing across dark mode change", recreatedSheet!!.requireDialog().isShowing)
        assertEquals(0, recreatedSheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress)
        assertEquals(SAVED, settledStoredContent())

        recreatedSheet.requireDialog().findViewById<View>(R.id.cancel_history_button).performClick()
        idle()
        assertTheSheetClosedAndTheEditorShowsTheStoredNote()
    }

    private fun assertTheSheetClosedAndTheEditorShowsTheStoredNote() {
        waitUntil("the editor shows the stored note") { editor()?.text?.toString() == SAVED }

        assertNull(controller.get().supportFragmentManager.findFragmentByTag(HistoryBottomSheetDialog.TAG))
        assertTrue("a sheet is still showing", ShadowDialog.getShownDialogs().none { it.isShowing })
        assertEquals(SAVED, settledStoredContent())
        assertEquals(SAVED, editor()!!.text.toString())

        val sheet = openHistory()
        assertTrue("History did not open again", sheet.requireDialog().isShowing)
    }

    private fun openHistory(): HistoryBottomSheetDialog {
        val fragment = editorFragment()
        val sheet = HistoryBottomSheetDialog()
        sheet.show(fragment.parentFragmentManager, ReflectionHelpers.getField<Note>(fragment, "mNote"))
        idle()
        return sheet
    }

    private fun editorIntent(): Intent = Intent(application, NoteEditorActivity::class.java)
        .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)

    // Null while the bucket's background store is writing the note and it can't be read.
    private fun storedContent(): String? = runCatching { application.mBuckets.notes.get(NOTE_KEY).content }.getOrNull()

    // Runs any pending autosave, then lets the bucket's background store finish.
    private fun settledStoredContent(): String? {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        Thread.sleep(500)
        waitUntil("the stored note can be read") { storedContent() != null }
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
        private const val NOTE_KEY = "history-restore-test-note"
        private const val SAVED = "Saved note text"
        private const val REVISION = "Older revision text"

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
