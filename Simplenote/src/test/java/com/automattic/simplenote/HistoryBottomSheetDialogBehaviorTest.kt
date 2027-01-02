package com.automattic.simplenote

import android.app.Application
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.DateTimeUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HistoryBottomSheetDialogBehaviorTest {
    private lateinit var defaultTimeZone: TimeZone
    private lateinit var controller: ActivityController<FragmentActivity>
    private lateinit var activity: FragmentActivity
    private lateinit var host: Fragment
    private val actions = mutableListOf<String>()
    private val updatedContents = mutableListOf<String>()

    @Before
    fun setUp() {
        holdSheetAnimations()
        defaultTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("GMT"))
        controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        activity = controller.setup().get()
        host = Fragment()
        activity.supportFragmentManager.beginTransaction().add(host, "history-host").commitNow()
        registerListeners(activity, host)
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(defaultTimeZone)
    }

    @Test
    fun seekBarUpdatesNoteContentAndRestoreEnabledState() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val sheet = HistoryBottomSheetDialog()

        sheet.show(activity.supportFragmentManager, currentNote)
        assertFalse(sheet.isHistoryLoaded)
        assertFalse(sheet.didTapOnButton())

        val gen = sheet.beginRevisionsRequest()
        sheet.onRevisionsResult(gen, RevisionsResult.Success(listOf(olderRevision)))

        assertTrue(sheet.isHistoryLoaded)
        val robot = HistorySheetRobot(sheet)

        assertEquals(1, robot.versions)
        assertEquals(1, robot.position)

        robot.moveTo(0)
        assertTrue(updatedContents.contains("Older body"))
        assertTrue(robot.isRestoreEnabled)
        assertEquals(DateTimeUtils.getDateTextString(activity, olderRevision.modificationDate), robot.date)

        robot.moveTo(1)
        assertTrue(updatedContents.contains("Current body"))
        assertFalse(robot.isRestoreEnabled)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun noteUpdatedWhileShowingAnOlderRevisionBecomesTheNewestPositionOnly() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3)
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, currentNote)
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        val robot = HistorySheetRobot(sheet)
        robot.moveTo(0)
        updatedContents.clear()

        sheet.onNoteUpdated(syncedNote)

        assertFalse(updatedContents.contains("Synced body"))
        val olderDate = DateTimeUtils.getDateTextString(activity, olderRevision.modificationDate)
        assertEquals(olderDate, robot.date)

        robot.moveTo(1)
        assertEquals(listOf("Synced body"), updatedContents)
        assertEquals(DateTimeUtils.getDateTextString(activity, syncedNote.modificationDate), robot.date)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun noteUpdatedWhileShowingTheNewestPositionShowsTheUpdate() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3)
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, currentNote)
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        updatedContents.clear()

        sheet.onNoteUpdated(syncedNote)

        assertEquals(listOf("Synced body"), updatedContents)
        val date = HistorySheetRobot(sheet).date
        assertEquals(DateTimeUtils.getDateTextString(activity, syncedNote.modificationDate), date)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun noteUpdatedWhileTheHostIsStoppedReachesTheEditorAndTheNewestPosition() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3)
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, currentNote)
        controller.pause().stop()
        assertFalse(sheet.requireDialog().isShowing)

        // Before the revisions load, the editor receives the newest copy once the host starts again.
        sheet.onNoteUpdated(syncedNote)

        controller.restart().resume()
        assertEquals(listOf("Synced body"), updatedContents)
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        val robot = HistorySheetRobot(sheet)
        robot.moveTo(0)
        updatedContents.clear()
        robot.moveTo(1)
        assertEquals(listOf("Synced body"), updatedContents)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun cancelRestoreAndDismissNotifyListener() {
        val currentNote = note("rev-current", "Body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, currentNote)
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        actions.clear()

        HistorySheetRobot(sheet).tapCancel()
        assertTrue(sheet.didTapOnButton())
        assertEquals(listOf(HistoryBottomSheetDialog.ACTION_CANCEL), actions)

        sheet.requireDialog().dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(HistoryBottomSheetDialog.ACTION_CANCEL, HistoryBottomSheetDialog.ACTION_DISMISSED), actions)

        actions.clear()
        val secondSheet = HistoryBottomSheetDialog()
        secondSheet.show(activity.supportFragmentManager, currentNote)
        assertFalse(secondSheet.didTapOnButton())

        secondSheet.onRevisionsResult(
            secondSheet.beginRevisionsRequest(),
            RevisionsResult.Success(listOf(olderRevision)),
        )
        val secondRobot = HistorySheetRobot(secondSheet)
        secondRobot.moveTo(0)
        secondRobot.tapRestore()
        assertTrue(secondSheet.didTapOnButton())
        assertTrue(actions.contains(HistoryBottomSheetDialog.ACTION_RESTORE))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun survivesActivityRecreationPreservingSliderPositionAndDeliveringActions() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val original = HistoryBottomSheetDialog()
        original.show(activity.supportFragmentManager, currentNote)
        original.onRevisionsResult(original.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        HistorySheetRobot(original).moveTo(0)
        actions.clear()
        updatedContents.clear()

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        val recreatedActivity = controller.get()
        val recreatedHost = recreatedActivity.supportFragmentManager.findFragmentByTag("history-host")!!
        registerListeners(recreatedActivity, recreatedHost)
        val recreatedSheet = recreatedActivity.supportFragmentManager.findFragmentByTag(HistoryBottomSheetDialog.TAG)
            as? HistoryBottomSheetDialog
        assertNotNull(recreatedSheet)
        assertNotSame(original, recreatedSheet)
        assertTrue(recreatedSheet!!.isHistoryLoaded)
        val robot = HistorySheetRobot(recreatedSheet)
        assertEquals(0, robot.position)
        assertTrue(robot.isRestoreEnabled)

        robot.tapRestore()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(HistoryBottomSheetDialog.ACTION_RESTORE), actions)
    }

    @Test
    fun aLoadingSheetShowsTheSpinnerAndNoControls() {
        val sheet = showSheet()
        val robot = HistorySheetRobot(sheet)

        assertTrue(robot.isLoading)
        assertNull(robot.error)
        assertNoControls(robot)
        assertFalse(sheet.isHistoryLoaded)
    }

    @Test
    fun aFailedLoadShowsTheErrorAndNoControls() {
        val sheet = showSheet()

        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Failure)

        val robot = HistorySheetRobot(sheet)
        assertEquals(activity.getString(R.string.error_history), robot.error)
        assertFalse(robot.isLoading)
        assertNoControls(robot)
        assertFalse(sheet.isHistoryLoaded)
    }

    @Test
    fun aLoadedSheetStartsAtTheNewestVersionWithItsDate() {
        val sheet = showLoadedSheet(older = 4)
        val robot = HistorySheetRobot(sheet)

        assertEquals(4, robot.versions)
        assertEquals(4, robot.position)
        assertEquals(dateOfDay(5), robot.date)
        assertFalse(robot.isLoading)
        assertNull(robot.error)
        assertTrue(robot.isCancelShown)
        assertTrue(robot.isRestoreShown)
        assertFalse(robot.isRestoreEnabled)
        assertEquals("showing the newest version sends nothing", emptyList<String>(), updatedContents)
    }

    @Test
    fun everyPositionHasItsOwnContentAndDate() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 4))

        for (position in 3 downTo 0) {
            updatedContents.clear()
            robot.moveTo(position)

            assertEquals(position, robot.position)
            assertEquals(listOf("Version $position"), updatedContents)
            assertEquals(dateOfDay(position + 1), robot.date)
            assertTrue(robot.isRestoreEnabled)
        }

        updatedContents.clear()
        robot.moveTo(4)
        assertEquals(listOf("Current body"), updatedContents)
        assertEquals(dateOfDay(5), robot.date)
        assertFalse(robot.isRestoreEnabled)
    }

    @Test
    fun pickingTheSelectedVersionAgainSendsNothing() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 4))
        robot.moveTo(2)
        updatedContents.clear()

        robot.moveTo(2)

        assertEquals(emptyList<String>(), updatedContents)
    }

    @Test
    fun aDragSendsEachVersionItPassesOnce() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 4))

        robot.drag(from = 1f, to = 0f)
        assertTrue("expected coalesced live updates, got $updatedContents", updatedContents.size in 1..4)
        assertEquals("Version 0", updatedContents.last())
        assertEquals(0, robot.position)

        updatedContents.clear()
        robot.drag(from = 0f, to = 1f)
        assertTrue("expected coalesced live updates, got $updatedContents", updatedContents.size in 1..4)
        assertEquals("Current body", updatedContents.last())
        assertEquals(4, robot.position)
    }

    @Test
    fun aFastDragAcrossManyRevisionsCoalescesContentUpdatesAndDeliversFinalVersion() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 24))

        robot.dragAcrossTrack(from = 1f, to = 0f, stepDelayMs = 0L)

        assertEquals(0, robot.position)
        assertEquals(dateOfDay(1), robot.date)
        assertTrue(
            "expected bounded coalesced emissions (< 10 of 24), got ${updatedContents.size}: $updatedContents",
            updatedContents.size in 1..10,
        )
        assertEquals("Version 0", updatedContents.last())
    }

    @Test
    fun tappingRestoreBeforeThrottleFiresFlushesSelectedRevisionBeforeRestoreAction() {
        val events = mutableListOf<String>()
        activity.supportFragmentManager.setFragmentResultListener(
            HistoryBottomSheetDialog.REQUEST_KEY_ACTION,
            host,
        ) { _, bundle ->
            bundle.getString(HistoryBottomSheetDialog.RESULT_ACTION)?.let { events.add("action:$it") }
        }
        activity.supportFragmentManager.setFragmentResultListener(
            HistoryBottomSheetDialog.REQUEST_KEY_UPDATE_NOTE,
            host,
        ) { _, bundle ->
            bundle.getString(HistoryBottomSheetDialog.RESULT_CONTENT)?.let { events.add("content:$it") }
        }

        val robot = HistorySheetRobot(showLoadedSheet(older = 24))
        events.clear()

        // Fast drag without lifting finger leaves the final revision queued in the throttle window.
        robot.dragAcrossTrack(from = 1f, to = 0f, stepDelayMs = 0L, release = false)
        assertFalse(
            "final version should still be pending before release/throttle",
            events.contains("content:Version 0"),
        )

        robot.tapRestoreImmediately()
        shadowOf(Looper.getMainLooper()).idle()

        val flushIndex = events.indexOfLast { it == "content:Version 0" }
        val restoreIndex = events.indexOfLast { it == "action:${HistoryBottomSheetDialog.ACTION_RESTORE}" }
        assertTrue("expected pending content flush before ACTION_RESTORE, got $events", flushIndex >= 0)
        assertTrue("expected flush before restore, got $events", flushIndex < restoreIndex)
    }

    @Test
    fun aPreviewWaitingWhenTheHostStopsReachesTheEditorWhenItStartsAgain() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 24))
        updatedContents.clear()
        robot.dragAcrossTrack(from = 1f, to = 0f, stepDelayMs = 0L, release = false)
        assertFalse(updatedContents.contains("Version 0"))

        controller.pause().stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        controller.restart().start().resume()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("Version 0", updatedContents.last())
    }

    @Test
    fun restoreSendsTheShownVersionAgainBeforeTheRestoreAction() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 4))
        robot.moveTo(1)
        updatedContents.clear()
        actions.clear()

        robot.tapRestore()

        assertEquals(listOf("Version 1"), updatedContents)
        assertEquals(listOf(HistoryBottomSheetDialog.ACTION_RESTORE), actions)
    }

    @Test
    fun cancelAndDismissCancelPendingThrottledPreviewUpdates() {
        val sheet = showLoadedSheet(older = 24)
        val robot = HistorySheetRobot(sheet)
        updatedContents.clear()

        robot.dragAcrossTrack(from = 1f, to = 0f, stepDelayMs = 0L, release = false)
        val countBeforeCancel = updatedContents.size
        robot.tapCancelImmediately()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

        assertEquals(countBeforeCancel, updatedContents.size)

        sheet.requireDialog().dismiss()
        shadowOf(Looper.getMainLooper()).idle()

        val secondSheet = showLoadedSheet(older = 24)
        val secondRobot = HistorySheetRobot(secondSheet)
        updatedContents.clear()

        secondRobot.dragAcrossTrack(from = 1f, to = 0f, stepDelayMs = 0L, release = false)
        val countBeforeDismiss = updatedContents.size
        secondSheet.requireDialog().dismiss()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

        assertEquals(countBeforeDismiss, updatedContents.size)
    }

    @Test
    fun aDragAcrossOnePositionSendsOneUpdate() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 1))

        robot.drag(from = 1f, to = 0f)
        assertEquals(listOf("Version 0"), updatedContents)

        updatedContents.clear()
        robot.drag(from = 0f, to = 1f)
        assertEquals(listOf("Current body"), updatedContents)
    }

    @Test
    fun theSliderTicksOnlyWhenTheUserMovesIt() {
        val sheet = showLoadedSheet(older = 4)
        val robot = HistorySheetRobot(sheet)
        sheet.onNoteUpdated(note("rev-current", "Synced body", 2024, Calendar.MARCH, 3))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nothing moved the slider", -1, robot.sliderHaptic)

        robot.moveTo(2)

        assertEquals(HapticFeedbackConstants.CLOCK_TICK, robot.sliderHaptic)
    }

    @Test
    fun restoreConfirmsWithAHaptic() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 4))
        robot.moveTo(2)

        robot.tapRestore()

        assertEquals(HapticFeedbackConstants.CONFIRM, robot.restoreHaptic)
    }

    @Test
    fun arrowKeysMoveTheSlider() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 4))
        robot.focusSlider()

        robot.press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(3, robot.position)
        assertEquals(listOf("Version 3"), updatedContents)
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, robot.sliderHaptic)

        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(4, robot.position)
        robot.press(KeyEvent.KEYCODE_MINUS)
        assertEquals(3, robot.position)
        robot.press(KeyEvent.KEYCODE_PLUS)
        assertEquals(4, robot.position)
    }

    @Test
    fun arrowKeysMoveASliderWithOneOlderVersion() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 1))
        robot.focusSlider()

        robot.press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(0, robot.position)
        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(1, robot.position)
    }

    @Test
    @Config(qualifiers = "ar-ldrtl")
    fun arrowKeysAreMirroredRightToLeft() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 4))
        robot.focusSlider()

        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(3, robot.position)
        robot.press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(4, robot.position)
    }

    // The slider's own values are Floats, which are not exact at every number of versions
    @Test
    fun aTalkBackStepMovesOneVersionAtAnyNumberOfVersions() {
        val sheet = showSheet()
        val robot = HistorySheetRobot(sheet)
        for (older in 1..30) {
            val revisions = (0 until older).map { note("rev-$it", "Version $it", 2024, Calendar.JANUARY, it + 1) }
            sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(revisions))

            val backwards = List(older) {
                robot.scroll(forward = false)
                robot.position
            }
            val forwards = List(older) {
                robot.scroll(forward = true)
                robot.position
            }

            assertEquals("$older older versions", (older - 1 downTo 0).toList(), backwards)
            assertEquals("$older older versions", (1..older).toList(), forwards)
        }
    }

    @Test
    fun aSecondArrowKeyBeforeTheNextFrameCountsFromTheFirst() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 5))
        robot.moveTo(3)
        robot.focusSlider()
        updatedContents.clear()

        robot.pressBeforeNextFrame(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT)

        assertEquals(1, robot.position)
        assertEquals(listOf("Version 2", "Version 1"), updatedContents)
    }

    @Test
    fun anArrowKeyBackBeforeTheNextFrameReturnsToTheSameVersion() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 5))
        robot.moveTo(3)
        robot.focusSlider()
        updatedContents.clear()

        robot.pressBeforeNextFrame(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)

        assertEquals(3, robot.position)
        assertEquals(listOf("Version 2", "Version 3"), updatedContents)
    }

    @Test
    fun aSecondTalkBackStepBeforeTheNextFrameCountsFromTheFirst() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 5))
        robot.moveTo(3)
        updatedContents.clear()

        robot.scrollTwiceBeforeNextFrame(forward = false)

        assertEquals(1, robot.position)
        assertEquals(listOf("Version 2", "Version 1"), updatedContents)
    }

    @Test
    @Config(qualifiers = "ar-ldrtl")
    fun aDragRunsTheOtherWayRightToLeft() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 1))

        robot.drag(from = 0f, to = 1f)

        assertEquals(listOf("Version 0"), updatedContents)
    }

    // Without this, dragging the thumb away from an end of the slider is the system's Back gesture.
    @Test
    fun theThumbIsKeptFromTheBackGesture() = assertTheThumbIsKeptFromBack(oldestAt = 0f)

    @Test
    @Config(qualifiers = "ar-ldrtl")
    fun theThumbIsKeptFromTheBackGestureRightToLeft() = assertTheThumbIsKeptFromBack(oldestAt = 1f)

    // The SeekBar took touches nearer to the sheet's edge than Material's slider does.
    @Test
    fun aDragFromTheSheetsEdgeMovesTheThumbThere() = assertADragFromTheEdgeMovesTheThumb(oldestIsLeft = true)

    @Test
    @Config(qualifiers = "ar-ldrtl")
    fun aDragFromTheSheetsEdgeMovesTheThumbThereRightToLeft() =
        assertADragFromTheEdgeMovesTheThumb(oldestIsLeft = false)

    // Android 6 has no Back gesture, and no way to keep anything from one.
    @Test
    @Config(sdk = [23])
    fun theSliderWorksWhereThereIsNoBackGesture() = assertADragFromTheEdgeMovesTheThumb(oldestIsLeft = true)

    @Test
    fun arrowDownLeavesTheSliderWhereItIs() {
        val robot = HistorySheetRobot(showLoadedSheet(older = 4))
        robot.moveTo(2)
        robot.focusSlider()

        val isTaken = robot.press(KeyEvent.KEYCODE_DPAD_DOWN)

        assertEquals(2, robot.position)
        // Either the system moves the focus on, or the sheet did.
        assertFalse("the slider keeps the focus", isTaken && robot.isSliderFocused)
    }

    private fun assertTheThumbIsKeptFromBack(oldestAt: Float) {
        val robot = HistorySheetRobot(showLoadedSheet(older = 4))

        listOf(0 to oldestAt, 4 to 1 - oldestAt, 2 to 0.5f).forEach { (position, fraction) ->
            robot.moveTo(position)

            val thumb = robot.thumbCenter(fraction)
            val kept = robot.gestureExclusion().single()
            assertTrue("$kept does not cover $thumb", kept.contains(thumb.x, thumb.y))
            assertEquals(thumb.x.toFloat(), kept.exactCenterX(), 1f)
            // Back still works beside the rest of the slider
            assertEquals(robot.px(48.dp), kept.width().toFloat(), 1f)
        }
    }

    private fun assertADragFromTheEdgeMovesTheThumb(oldestIsLeft: Boolean) {
        val sheet = showLoadedSheet(older = 4)
        val robot = HistorySheetRobot(sheet)

        robot.moveTo(0)
        updatedContents.clear()
        robot.dragFromEdge(left = oldestIsLeft, distance = 11.dp)
        assertEquals(2, robot.position)
        assertEquals(listOf("Version 1", "Version 2"), updatedContents)

        robot.moveTo(4)
        robot.dragFromEdge(left = !oldestIsLeft, distance = 11.dp)
        assertEquals(2, robot.position)
        assertTrue(sheet.requireDialog().isShowing)
    }

    private fun showSheet(): HistoryBottomSheetDialog {
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, note("rev-current", "Current body", 2024, Calendar.JANUARY, 5))
        shadowOf(Looper.getMainLooper()).idle()
        return sheet
    }

    // Version 0 is the oldest, from 1 January; each next one is a day later, and the current note the newest.
    private fun showLoadedSheet(older: Int): HistoryBottomSheetDialog {
        val sheet = showSheet()
        val revisions = (0 until older).map { note("rev-$it", "Version $it", 2024, Calendar.JANUARY, it + 1) }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(revisions))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        return sheet
    }

    // In a sheet with fewer than four older versions, the current note keeps this date.
    private fun dateOfDay(day: Int): String = DateTimeUtils.getDateTextString(
        activity,
        note("date", "", 2024, Calendar.JANUARY, day).modificationDate,
    )

    private fun assertNoControls(robot: HistorySheetRobot) {
        assertFalse(robot.isSliderShown)
        assertFalse(robot.isCancelShown)
        assertFalse(robot.isRestoreShown)
    }

    private fun registerListeners(targetActivity: FragmentActivity, owner: Fragment) {
        targetActivity.supportFragmentManager.setFragmentResultListener(
            HistoryBottomSheetDialog.REQUEST_KEY_ACTION,
            owner,
        ) { _, bundle ->
            bundle.getString(HistoryBottomSheetDialog.RESULT_ACTION)?.let(actions::add)
        }
        targetActivity.supportFragmentManager.setFragmentResultListener(
            HistoryBottomSheetDialog.REQUEST_KEY_UPDATE_NOTE,
            owner,
        ) { _, bundle ->
            bundle.getString(HistoryBottomSheetDialog.RESULT_CONTENT)?.let(updatedContents::add)
        }
    }

    private fun note(key: String, body: String, year: Int, month: Int, day: Int): Note = Note(key).apply {
        content = body
        modificationDate = Calendar.getInstance(TimeZone.getTimeZone("GMT")).apply {
            clear()
            set(year, month, day, 12, 0, 0)
        }
    }
}
