package com.automattic.simplenote

import com.automattic.simplenote.models.Note
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Info sheet opens at half height: a drag brings up the rows below it, and a drag down still closes it. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = "w640dp-h280dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InfoSheetReachTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun aDragUpReachesTheLastRowWithLargeTextAndDragsDownClose() {
        RuntimeEnvironment.setFontScale(2f)
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val sheet = InfoBottomSheetDialog()
                sheet.show(activity.supportFragmentManager, Note("info-reach-note").apply { content = "Hello" })
                val robot = InfoSheetRobot(sheet)
                assertFalse(robot.isOnScreen(R.string.characters))

                robot.dragUp()
                robot.dragUp()

                assertTrue(robot.isOnScreen(R.string.characters))

                var drags = 0
                while (sheet.dialog?.isShowing == true && drags++ < 3) {
                    robot.dragDown()
                }
                assertFalse(sheet.dialog?.isShowing == true)
            }
        }
    }
}
