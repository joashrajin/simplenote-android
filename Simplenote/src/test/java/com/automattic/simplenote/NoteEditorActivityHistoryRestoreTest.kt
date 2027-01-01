package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

/**
 * The history sheet shows an older revision in the editor and is not saved. When the system rebuilds NoteEditorActivity
 * with the sheet open, after the process was killed in the background or after a configuration change the activity
 * does not handle (dark mode), the sheet must stay open at that revision. A killed process loses the revisions, so
 * the editor loads them again. If it can't, the sheet must close, the editor must show the stored note, and History
 * must open again. The production Simplenote application runs, because the editor loads its note from
 * the application's notes bucket. Robolectric's Bouncy Castle refuses version 1 BKS key stores unless told otherwise,
 * and the Simperium client loads one for its pinned certificates when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityHistoryRestoreTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>
    private lateinit var olderRevision: Note
    private var revisionRequests = 0

    @Before
    fun openNoteAndPreviewAnOlderRevision() {
        application = ApplicationProvider.getApplicationContext()
        holdSheetAnimations()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = SAVED
        note.save()
        waitUntil("the note is stored") { storedContent() == SAVED }

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup()
        waitUntil("the editor shows the note") { editor()?.text?.toString() == SAVED }

        val sheet = openHistory()
        olderRevision = revision(REVISION)
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        HistorySheetRobot(sheet).moveTo(0)
        idle()
        assertEquals(REVISION, editor()!!.text.toString())
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun returningAfterProcessDeathKeepsTheSheetAtTheSelectedRevisionAndCancelShowsTheStoredNote() {
        returnAfterProcessDeath {
            // Simperium refuses the first request, because a new process has not connected yet. The selected
            // revision is not at the slider position it had.
            if (revisionRequests == 1) {
                RevisionsResult.Failure
            } else {
                RevisionsResult.Success(listOf(revision(OLDEST_REVISION), olderRevision))
            }
        }

        waitUntil("the editor shows the selected revision") { editor()?.text?.toString() == REVISION }
        val sheet = historySheet()!!
        assertTrue(sheet.isHistoryLoaded)
        assertEquals(1, HistorySheetRobot(sheet).position)
        assertTrue(HistorySheetRobot(sheet).isRestoreEnabled)
        assertEquals(SAVED, settledStoredContent())

        HistorySheetRobot(sheet).tapCancel()
        idle()
        assertTheSheetClosedAndTheEditorShowsTheStoredNote()
    }

    @Test
    fun aRebuiltSheetWhoseRevisionsFailToLoadClosesAndTheEditorShowsTheStoredNote() {
        returnAfterProcessDeath { RevisionsResult.Failure }
        waitUntil("the editor asks for the revisions again") { revisionRequests > 1 }

        assertTheOpenSheetClosesOnceTheRevisionsTimeOut()
    }

    @Test
    fun aRebuiltSheetWhoseRevisionsNeverArriveClosesAndTheEditorShowsTheStoredNote() {
        returnAfterProcessDeath { awaitCancellation() }
        waitUntil("the editor asks for the revisions") { revisionRequests == 1 }

        assertTheOpenSheetClosesOnceTheRevisionsTimeOut()
    }

    @Test
    fun switchingDarkModeWhileTheRevisionsLoadDoesNotLeaveTheSheetLoading() {
        // The request of the editor that goes is cancelled with it.
        historySheet()!!.beginRevisionsRequest()

        RuntimeEnvironment.setQualifiers("+night")
        controller.configurationChange(Configuration(application.resources.configuration))

        assertTheOpenSheetClosesOnceTheRevisionsTimeOut()
    }

    @Test
    fun switchingDarkModeKeepsTheSheetAtTheSelectedRevisionAndCancelShowsTheStoredNote() {
        val activityBefore = controller.get()

        RuntimeEnvironment.setQualifiers("+night")
        controller.configurationChange(Configuration(application.resources.configuration))

        // NoteEditorActivity does not handle a uiMode change, so the system rebuilds it.
        assertNotSame(activityBefore, controller.get())
        waitUntil("the editor shows the selected revision") { editor()?.text?.toString() == REVISION }

        val recreatedSheet = historySheet()
        assertNotNull(recreatedSheet)
        assertTrue("the sheet closed", recreatedSheet!!.requireDialog().isShowing)
        assertEquals(0, HistorySheetRobot(recreatedSheet).position)
        assertEquals(SAVED, settledStoredContent())

        HistorySheetRobot(recreatedSheet).tapCancel()
        idle()
        assertTheSheetClosedAndTheEditorShowsTheStoredNote()
    }

    @Test
    fun cancelInARebuiltEditorKeepsTextStoredMeanwhile() {
        switchToDarkMode()
        waitUntil("the editor shows the selected revision") { editor()?.text?.toString() == REVISION }

        // Another editor of the same note saves, and this one does not hear of it.
        val newer: Note = application.mBuckets.notes.get(NOTE_KEY)
        newer.content = NEWER
        newer.save()
        waitUntil("the newer text is stored") {
            storedContent() == NEWER && application.mBuckets.notes.getUnstored(NOTE_KEY) == null
        }

        HistorySheetRobot(historySheet()!!).tapCancel()
        idle()
        assertNull(historySheet())

        assertEquals(NEWER, settledStoredContent())
        editorFragment().saveNoteNow()
        assertEquals(NEWER, settledStoredContent())
    }

    @Test
    fun restoreWaitsUntilTheRebuiltEditorHasLoadedItsNote() {
        val load = CompletableDeferred<Unit>()
        switchToDarkMode { holdNoteLoads(until = load) }
        idle()

        val robot = HistorySheetRobot(historySheet()!!)
        assertTrue(historySheet()!!.isHistoryLoaded)
        assertNull(ReflectionHelpers.getField<Note?>(editorFragment(), "mNote"))
        assertFalse("Restore has no note to save into yet", robot.isRestoreEnabled)

        robot.moveTo(1)
        robot.moveTo(0)
        idle()
        assertFalse("Restore has no note to save into yet", robot.isRestoreEnabled)

        load.complete(Unit)
        waitUntil("Restore is enabled") { robot.isRestoreEnabled }
        assertNotNull(ReflectionHelpers.getField<Note?>(editorFragment(), "mNote"))
        assertEquals(REVISION, editor()!!.text.toString())

        robot.tapRestore()
        waitUntil("the restored revision is stored") { storedContent() == REVISION }
        assertEquals(REVISION, editor()!!.text.toString())
        assertEquals(REVISION, settledStoredContent())
    }

    @Test
    fun theNewestVersionHasTheTextTypedJustBeforeHistoryOpened() {
        HistorySheetRobot(historySheet()!!).tapCancel()
        idle()
        assertNull(historySheet())
        // The server has two versions, so History opens.
        markSynced(version = 2)

        editor()!!.append(TYPED)
        editorFragment().showHistory()
        idle()
        val sheet = historySheet()!!
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        val robot = HistorySheetRobot(sheet)
        robot.moveTo(0)
        idle()
        assertEquals(REVISION, editor()!!.text.toString())

        robot.moveTo(1)
        idle()

        assertEquals(SAVED + TYPED, editor()!!.text.toString())
        assertEquals(SAVED + TYPED, settledStoredContent())
    }

    @Test
    fun historyReopenedSoonAfterCancelWaitsItsFullTimeForTheVersions() {
        assertHistoryOpenedAgainWaitsItsFullTime { cancelHistory() }
    }

    // As the two-pane layout closes its sheets. The dialog then reports no dismissal to the editor.
    @Test
    fun historyOpenedAgainAfterTheSheetWasClosedFromCodeWaitsItsFullTime() {
        assertHistoryOpenedAgainWaitsItsFullTime {
            historySheet()!!.dismiss()
            idle()
            assertNull(historySheet())
        }
    }

    @Test
    fun cancelAndRestoreLeaveNoHistoryTimerBehind() {
        // A rebuilt sheet whose revisions stall arms the rebuilt-sheet timeout; Cancel must clear it.
        returnAfterProcessDeath { awaitCancellation() }
        waitUntil("the rebuilt sheet arms its timeout") { isHistoryTimerPending() }
        HistorySheetRobot(historySheet()!!).tapClose()
        idle()
        assertNull(historySheet())
        assertFalse("Cancel left the timer", isHistoryTimerPending())

        holdRevisions()
        markSynced(version = 2)

        editorFragment().showHistory()
        idle()
        assertFalse("Normal showHistory should not arm the legacy dismissal timer", isHistoryTimerPending())

        val sheet = historySheet()!!
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        HistorySheetRobot(sheet).moveTo(0)
        idle()
        HistorySheetRobot(sheet).tapRestore()
        idle()
        assertNull(historySheet())
        assertFalse("Restore left the timer", isHistoryTimerPending())
    }

    @Test
    fun theTimeoutLeavesASheetThatLoadedItsVersionsOpen() {
        val gate = CompletableDeferred<RevisionsResult>()
        returnAfterProcessDeath { gate.await() }
        waitUntil("the rebuilt sheet arms its timeout") { isHistoryTimerPending() }
        val sheet = historySheet()!!
        gate.complete(RevisionsResult.Success(listOf(olderRevision)))
        waitUntil("the sheet loaded its versions") { sheet.isHistoryLoaded }
        assertTrue("the timer is not running", isHistoryTimerPending())

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))

        assertFalse("the timer did not run", isHistoryTimerPending())
        assertNull(ShadowToast.getTextOfLatestToast())
        assertTrue("the sheet closed", sheet.requireDialog().isShowing)
        assertEquals(REVISION, editor()!!.text.toString())
        assertEquals(SAVED, settledStoredContent())
    }

    // NoteEditorActivity does not handle a uiMode change, so the system rebuilds it. [onEditorCreated] runs before the
    // rebuilt editor loads its note.
    private fun switchToDarkMode(onEditorCreated: NoteEditorFragment.() -> Unit = {}) {
        val activityBefore = controller.get()
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
                (activity as NoteEditorActivity).supportFragmentManager.fragments
                    .filterIsInstance<NoteEditorFragment>().single().onEditorCreated()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        application.registerActivityLifecycleCallbacks(callbacks)
        try {
            RuntimeEnvironment.setQualifiers("+night")
            controller.configurationChange(Configuration(application.resources.configuration))
        } finally {
            application.unregisterActivityLifecycleCallbacks(callbacks)
        }
        assertNotSame(activityBefore, controller.get())
    }

    private fun NoteEditorFragment.holdNoteLoads(until: CompletableDeferred<Unit>) {
        val repository = object : NotesRepository by notesRepository {
            override suspend fun getNote(key: String): Note? {
                until.await()
                return notesRepository.getNote(key)
            }
        }
        ReflectionHelpers.setField(this, "mNoteEditorStreams", NoteEditorStreams(repository, lifecycleScope))
    }

    // What syncing leaves behind: the server has the stored note as [version].
    private fun markSynced(version: Int) {
        val bucket = application.mBuckets.notes
        val synced = JSONObject(bucket.get(NOTE_KEY).properties.toString())
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore")
            .saveGhost(bucket, Ghost(NOTE_KEY, version, synced))
    }

    // The system saves the activity's state when it stops, then kills the process in the background.
    private fun returnAfterProcessDeath(loadRevisions: suspend () -> RevisionsResult) {
        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()

        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).create(savedState)
        val editor = editorFragment()
        val repository = object : NotesRepository by editor.notesRepository {
            override suspend fun getRevisions(key: String, max: Int): RevisionsResult {
                revisionRequests++
                return loadRevisions()
            }
        }
        ReflectionHelpers.setField(
            editor,
            "mNoteEditorStreams",
            NoteEditorStreams(repository, editor.lifecycleScope),
        )
        controller.start().restoreInstanceState(savedState).postCreate(savedState).resume().visible()
    }

    private fun assertTheOpenSheetClosesOnceTheRevisionsTimeOut() {
        waitUntil("the editor shows the stored note") { editor()?.text?.toString() == SAVED }
        assertTrue("the sheet closed before the timeout", historySheet()!!.requireDialog().isShowing)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))

        assertEquals(application.getString(R.string.error_history), ShadowToast.getTextOfLatestToast())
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

    private fun assertHistoryOpenedAgainWaitsItsFullTime(closeHistory: () -> Unit) {
        cancelHistory()
        holdRevisions()
        markSynced(version = 2)
        editorFragment().showHistory()
        idle()
        closeHistory()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        editorFragment().showHistory()
        idle()

        // Eleven seconds after the first History opened, five after this one
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))

        assertNull(ShadowToast.getTextOfLatestToast())
        assertTrue("the sheet closed early", historySheet()!!.requireDialog().isShowing)
        assertFalse(isHistoryTimerPending())

        // Past ten seconds on the reopened sheet: stays open in-sheet with no legacy error toast.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))

        assertNull(ShadowToast.getTextOfLatestToast())
        assertTrue("the sheet should stay open for in-sheet recovery", historySheet()!!.requireDialog().isShowing)
    }

    private fun cancelHistory() {
        val sheet = historySheet()!!
        // A loading sheet has no Cancel to tap.
        if (!sheet.isHistoryLoaded) {
            sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
            idle()
        }
        HistorySheetRobot(sheet).tapCancel()
        idle()
        assertNull(historySheet())
    }

    // As on a slow connection: the versions History asks for don't arrive.
    private fun holdRevisions() {
        val editor = editorFragment()
        val repository = object : NotesRepository by editor.notesRepository {
            override suspend fun getRevisions(key: String, max: Int): RevisionsResult = awaitCancellation()
        }
        ReflectionHelpers.setField(editor, "mNoteEditorStreams", NoteEditorStreams(repository, editor.lifecycleScope))
    }

    private fun isHistoryTimerPending(): Boolean =
        ReflectionHelpers.getField<Handler>(editorFragment(), "mHistoryTimeoutHandler")
            .hasCallbacks(ReflectionHelpers.getField(editorFragment(), "mHistoryTimeoutRunnable"))

    private fun openHistory(): HistoryBottomSheetDialog {
        val fragment = editorFragment()
        val sheet = HistoryBottomSheetDialog()
        sheet.show(fragment.parentFragmentManager, ReflectionHelpers.getField<Note>(fragment, "mNote"))
        idle()
        return sheet
    }

    private fun historySheet(): HistoryBottomSheetDialog? = controller.get().supportFragmentManager
        .findFragmentByTag(HistoryBottomSheetDialog.TAG) as? HistoryBottomSheetDialog

    private fun revision(text: String) = Note(NOTE_KEY).apply {
        content = text
        modificationDate = Calendar.getInstance()
    }

    private fun editorIntent(): Intent = Intent(application, NoteEditorActivity::class.java)
        .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)

    // Null while the bucket's background store is writing the note and it can't be read.
    private fun storedContent(): String? = runCatching { application.mBuckets.notes.get(NOTE_KEY).content }.getOrNull()

    // Runs any pending autosave, then lets the bucket's background store finish.
    private fun settledStoredContent(): String? {
        RobolectricTestSync.settle(Duration.ofSeconds(5))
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
        private const val OLDEST_REVISION = "Oldest revision text"
        private const val NEWER = "Newer text from another editor"
        private const val TYPED = ", typed just now"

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
