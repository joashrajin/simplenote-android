package com.automattic.simplenote

import android.os.Looper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** Every row of the share sheet can be brought on screen in a short window, and a drag down still closes it. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShareSheetReachTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    @Config(qualifiers = PHONE_LANDSCAPE)
    fun everyRowOfAPublishedNoteIsReachableInLandscape() = assertEveryRowReachable(published = true, fontScale = 1f)

    @Test
    @Config(qualifiers = PHONE_LANDSCAPE)
    fun everyRowOfAPublishedNoteIsReachableInLandscapeWithLargeText() =
        assertEveryRowReachable(published = true, fontScale = 2f)

    @Test
    @Config(qualifiers = PHONE_LANDSCAPE)
    fun everyRowOfAnUnpublishedNoteIsReachableInLandscapeWithLargeText() =
        assertEveryRowReachable(published = false, fontScale = 2f)

    @Test
    @Config(qualifiers = SPLIT_SCREEN)
    fun everyRowIsReachableInAHalfScreenWindowWithLargeText() =
        assertEveryRowReachable(published = true, fontScale = 2f)

    @Test
    @Config(qualifiers = SPLIT_SCREEN)
    fun everyRowIsReachableInAHalfScreenWindow() = assertEveryRowReachable(published = true, fontScale = 1f)

    @Test
    @Config(qualifiers = ScreenshotHarness.DEVICE)
    fun everyRowIsReachableInPortraitWithLargeText() = assertEveryRowReachable(published = true, fontScale = 2f)

    @Test
    @Config(qualifiers = ScreenshotHarness.DEVICE)
    fun aDragDownClosesTheSheet() = withSheet(published = true, fontScale = 1f) { sheet ->
        ShareSheetRobot(sheet).dragDown()

        assertFalse(sheet.requireDialog().isShowing)
    }

    @Test
    @Config(qualifiers = SPLIT_SCREEN)
    fun aDragUpScrollsAndADragDownClosesAShortSheet() = withSheet(published = true, fontScale = 2f) { sheet ->
        val robot = ShareSheetRobot(sheet)
        val before = robot.top(ShareRow.COLLABORATE)

        robot.dragUp()

        assertTrue(sheet.requireDialog().isShowing)
        val after = robot.top(ShareRow.COLLABORATE)
        assertTrue("the sheet should have scrolled from $before, is at $after", after < before)

        // A drag down scrolls back to the start, and what is left of it, or the next one, moves the sheet.
        robot.dragDown()
        if (sheet.dialog?.isShowing == true) {
            robot.dragDown()
        }

        assertFalse(sheet.dialog?.isShowing == true)
    }

    private fun assertEveryRowReachable(published: Boolean, fontScale: Float) =
        withSheet(published, fontScale) { sheet ->
            val robot = ShareSheetRobot(sheet)
            robot.rows().also { assertEquals(if (published) 6 else 4, it.size) }.forEach(robot::assertReachable)
        }

    private fun withSheet(published: Boolean, fontScale: Float, check: (ShareBottomSheetDialog) -> Unit) {
        RuntimeEnvironment.setFontScale(fontScale)
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(fontScale, activity.resources.configuration.fontScale)
                val note = Note("share-reach-note").apply {
                    if (published) {
                        setProperty(Note.PUBLISH_URL_PROPERTY, "4x9K2m")
                        isPublished = true
                    }
                }
                val sheet = ShareBottomSheetDialog()
                sheet.show(activity.supportFragmentManager, note)
                repeat(20) { idle() }
                check(sheet)
            }
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    private companion object {
        const val PHONE_LANDSCAPE = "w640dp-h280dp-land-xhdpi"
        const val SPLIT_SCREEN = "w360dp-h320dp-xhdpi"
    }
}
