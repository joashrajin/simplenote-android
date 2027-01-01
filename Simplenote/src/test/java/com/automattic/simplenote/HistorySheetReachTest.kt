package com.automattic.simplenote

import android.os.Looper
import android.view.KeyEvent
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The History sheet keeps its controls on screen and its height while it loads, and a drag down still closes it. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistorySheetReachTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun holdSpinner() = holdSheetAnimations()

    @Test
    @Config(qualifiers = ScreenshotHarness.DEVICE)
    fun theControlsAreOnScreenInPortraitWithLargeText() = assertControlsOnScreen()

    @Test
    @Config(qualifiers = PHONE_LANDSCAPE)
    fun theControlsAreOnScreenInLandscapeWithLargeText() = assertControlsOnScreen()

    @Test
    @Config(qualifiers = SPLIT_SCREEN)
    fun theControlsAreOnScreenInAHalfScreenWindowWithLargeText() = assertControlsOnScreen()

    @Test
    @Config(qualifiers = ScreenshotHarness.DEVICE)
    fun theSheetKeepsItsHeightWhenTheVersionsArrive() = withSheet(fontScale = 1f) { sheet, _ ->
        val loading = HistorySheetRobot(sheet).height
        assertTrue(loading > 0)

        load(sheet)

        assertEquals(loading, HistorySheetRobot(sheet).height)
    }

    @Test
    @Config(qualifiers = ScreenshotHarness.DEVICE)
    fun aDragDownClosesTheSheetAsDismissed() = withSheet(fontScale = 1f) { sheet, actions ->
        load(sheet)

        dragSheet(up = false)

        assertFalse(sheet.dialog?.isShowing == true)
        assertEquals(HistoryBottomSheetDialog.ACTION_DISMISSED, actions.last())
    }

    @Test
    @Config(qualifiers = ScreenshotHarness.DEVICE)
    fun theSliderIsMarkedOnlyWhileAKeyboardHasIt() = withSheet(fontScale = 1f) { sheet, _ ->
        load(sheet)
        val robot = HistorySheetRobot(sheet)
        robot.setTouched(true)
        val unmarked = robot.sliderPicture()

        robot.focusSlider()
        assertFalse("the slider shows no focus", unmarked.sameAs(robot.sliderPicture()))

        robot.setTouched(true)
        assertTrue("the mark stays after a touch", unmarked.sameAs(robot.sliderPicture()))

        robot.setTouched(false)
        assertFalse("a key brings no mark back", unmarked.sameAs(robot.sliderPicture()))

        robot.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue("the mark stays without the focus", unmarked.sameAs(robot.sliderPicture()))
    }

    private fun assertControlsOnScreen() = withSheet(fontScale = 2f) { sheet, _ ->
        load(sheet)

        HistorySheetRobot(sheet).assertControlsOnScreen()
    }

    private fun load(sheet: HistoryBottomSheetDialog) {
        val older = Note("history-reach-note").apply { content = "Older" }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(older)))
        repeat(20) { idle() }
    }

    private fun withSheet(fontScale: Float, check: (HistoryBottomSheetDialog, List<String>) -> Unit) {
        RuntimeEnvironment.setFontScale(fontScale)
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(fontScale, activity.resources.configuration.fontScale)
                val actions = mutableListOf<String>()
                activity.supportFragmentManager.setFragmentResultListener(
                    HistoryBottomSheetDialog.REQUEST_KEY_ACTION,
                    activity,
                ) { _, result -> actions += result.getString(HistoryBottomSheetDialog.RESULT_ACTION)!! }
                val sheet = HistoryBottomSheetDialog()
                sheet.show(activity.supportFragmentManager, Note("history-reach-note"), noteVersion = 2)
                sheet.beginRevisionsRequest()
                repeat(20) { idle() }
                check(sheet, actions)
            }
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    private companion object {
        const val PHONE_LANDSCAPE = "w640dp-h280dp-land-xhdpi"
        const val SPLIT_SCREEN = "w360dp-h320dp-xhdpi"
    }
}
