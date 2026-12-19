package com.automattic.simplenote

import android.app.Dialog
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.SeekBar
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.PrefUtils
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

/**
 * A large screen in landscape shows the editor as a pane of NotesActivity. With the pane's history sheet
 * showing an older revision and a remote update held back, rotating to portrait removes the pane and opens
 * the note in NoteEditorActivity, where newer text is saved. The sheet must close with the pane rather than
 * come back over the note list, and no history callback of the removed pane may crash or save the pane's
 * stale copy over the newer text. The production Simplenote application runs, because the editor loads its
 * note from the application's notes bucket. Simperium's arrival of the update is simulated in the order
 * Simperium runs it: the editor's before-update callback, the store, then the remote-change callback.
 * Robolectric's Bouncy Castle refuses version 1 BKS key stores unless told otherwise, and the Simperium client
 * loads one for its pinned certificates at startup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityHistoryRotationTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>
    private lateinit var pane: NoteEditorFragment
    private lateinit var sheet: HistoryBottomSheetDialog

    @Before
    fun previewAnOlderRevisionInThePaneWithAnUpdateHeld() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = SAVED
        note.save()
        waitUntil("the note is stored") { storedContent() == SAVED }

        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        controller.get().onNoteSelected(NOTE_KEY, null, false, false)
        pane = controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()
        waitUntil("the pane shows the note") { paneText() == SAVED }

        sheet = HistoryBottomSheetDialog()
        sheet.show(pane.parentFragmentManager, ReflectionHelpers.getField<Note>(pane, "mNote"))
        val olderRevision = Note(NOTE_KEY).apply {
            content = REVISION
            modificationDate = Calendar.getInstance()
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress = 0
        idle()

        val incoming: Note = application.mBuckets.notes.get(NOTE_KEY)
        incoming.content = REMOTE
        pane.onBeforeUpdateObject(application.mBuckets.notes, incoming)
        incoming.save()
        waitUntil("the update is stored") { storedContent() == REMOTE }
        pane.onNoteModifiedRemotely(application.mBuckets.notes.get(NOTE_KEY))
        idle()
        assertEquals(REVISION, paneText())
        assertTrue(sheet.requireDialog().isShowing)
    }

    @After
    fun closeNotes() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun rotatingToPortraitClosesTheSheetWithThePane() {
        rotateToPortraitAndSaveNewerText()

        // NotesActivity stops under NoteEditorActivity and starts again when the editor closes.
        controller.pause().stop()
        controller.restart().resume()
        idle()

        assertFalse("the sheet came back over the note list", sheet.isAdded || sheet.dialog?.isShowing == true)
        // The removed pane dropped the revision preview, as Cancel does.
        assertEquals(REMOTE, paneText())
        assertEquals(NEWER, settledStoredContent())
    }

    @Test
    fun cancelAfterRotatingKeepsTheNewerText() {
        rotateToPortraitAndSaveNewerText()

        val failure = runCatching {
            onSheetOrPane({ it.findViewById<View>(R.id.cancel_history_button).performClick() }) {
                pane.onHistoryCancelClicked()
            }
        }.exceptionOrNull()

        assertNothingBrokeAndNewerTextKept(failure)
    }

    @Test
    fun restoreAfterRotatingKeepsTheNewerText() {
        rotateToPortraitAndSaveNewerText()

        val failure = runCatching {
            onSheetOrPane({ it.findViewById<View>(R.id.restore_history_button).performClick() }) {
                pane.onHistoryRestoreClicked()
            }
        }.exceptionOrNull()

        assertNothingBrokeAndNewerTextKept(failure)
    }

    @Test
    fun dismissAfterRotatingKeepsTheNewerText() {
        rotateToPortraitAndSaveNewerText()

        val failure = runCatching {
            onSheetOrPane({ it.dismiss() }) { pane.onHistoryDismissed() }
        }.exceptionOrNull()

        assertNothingBrokeAndNewerTextKept(failure)
    }

    @Test
    fun callbacksOfASheetThatOutlivedItsPaneNeitherCrashNorSave() {
        // The pane goes without NotesActivity closing its sheet first, so the update is still held.
        controller.get().supportFragmentManager.beginTransaction().remove(pane).commitNow()
        idle()
        saveNewerText()

        val failures = listOf<() -> Unit>(
            { pane.onHistoryRestoreClicked() },
            { pane.onHistoryCancelClicked() },
            { pane.onHistoryDismissed() },
        ).mapNotNull { callback -> runCatching { callback() }.exceptionOrNull() }

        val stored = settledStoredContent()
        assertTrue("failure=${failures.firstOrNull()} stored='$stored'", failures.isEmpty() && stored == NEWER)
    }

    private fun rotateToPortraitAndSaveNewerText() {
        RuntimeEnvironment.setQualifiers("+port")
        controller.configurationChange()
        idle()

        val opened = shadowOf(controller.get()).nextStartedActivityForResult
        assertEquals(NoteEditorActivity::class.java.name, opened?.intent?.component?.className)
        assertTrue(controller.get().supportFragmentManager.fragments.none { it is NoteEditorFragment })
        saveNewerText()
    }

    // The portrait editor saves what is typed in it.
    private fun saveNewerText() {
        val note: Note = application.mBuckets.notes.get(NOTE_KEY)
        note.content = NEWER
        note.save()
        waitUntil("the newer text is stored") { storedContent() == NEWER }
    }

    // A sheet left over from the pane is used as a user would; a closed one can only reach the pane late.
    private fun onSheetOrPane(onSheet: (Dialog) -> Unit, onPane: () -> Unit) {
        val dialog = sheet.dialog
        if (sheet.isAdded && dialog != null) onSheet(dialog) else onPane()
        idle()
    }

    private fun assertNothingBrokeAndNewerTextKept(failure: Throwable?) {
        val stored = settledStoredContent()
        assertTrue("failure=$failure stored='$stored'", failure == null && stored == NEWER)
        assertFalse("the sheet is still open", sheet.isAdded || sheet.dialog?.isShowing == true)
    }

    // The pane's editor, also once the pane is removed and its view destroyed.
    private fun paneText(): String = ReflectionHelpers.getField<EditText>(pane, "mContentEditText").text.toString()

    // Null until the bucket's background store has written the new note.
    private fun storedContent(): String? = runCatching { application.mBuckets.notes.get(NOTE_KEY).content }.getOrNull()

    // Runs any pending autosave, then lets the bucket's background store finish.
    private fun settledStoredContent(): String? {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        Thread.sleep(500)
        return storedContent()
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        // The editor loads its note and the bucket stores on background threads.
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
        private const val NOTE_KEY = "history-rotation-test-note"
        private const val SAVED = "Saved before history opened"
        private const val REVISION = "An older revision"
        private const val REMOTE = "Edited on another device"
        private const val NEWER = "Typed after the rotation"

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
