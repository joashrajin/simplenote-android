package com.automattic.simplenote

import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.swipeDown
import androidx.test.espresso.action.ViewActions.swipeUp
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.google.android.material.bottomsheet.BottomSheetDialog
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
        swipe(R.id.share_collaborate_button, swipeDown())

        assertFalse(sheet.requireDialog().isShowing)
    }

    @Test
    @Config(qualifiers = SPLIT_SCREEN)
    fun aDragUpScrollsAndADragDownClosesAShortSheet() = withSheet(published = true, fontScale = 2f) { sheet ->
        val collaborate = view(sheet, R.id.share_collaborate_button)
        val top = { IntArray(2).also(collaborate::getLocationOnScreen)[1] }
        val before = top()

        swipe(R.id.share_published_url, swipeUp())

        assertTrue(sheet.requireDialog().isShowing)
        assertTrue("the sheet should have scrolled from $before, is at ${top()}", top() < before)

        // A drag down scrolls back to the start, and what is left of it, or the next one, moves the sheet.
        swipe(R.id.share_collaborate_button, swipeDown())
        if (sheet.dialog?.isShowing == true) {
            swipe(R.id.share_collaborate_button, swipeDown())
        }

        assertFalse(sheet.dialog?.isShowing == true)
    }

    private fun assertEveryRowReachable(published: Boolean, fontScale: Float) =
        withSheet(published, fontScale) { sheet ->
            val rows = mutableListOf(R.id.share_collaborate_button, R.id.share_wp_post, R.id.share_other_button)
            rows += if (published) {
                listOf(R.id.share_unpublish_button, R.id.share_copy_link_button, R.id.share_open_link_button)
            } else {
                listOf(R.id.share_publish_button)
            }
            val window = sheet.requireDialog().window!!.decorView
            rows.forEach { id ->
                val row = view(sheet, id)
                row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
                idle()

                val visible = Rect()
                val name = row.resources.getResourceEntryName(id)
                if (row is TextView && row.text.isNotEmpty()) {
                    val needed = row.layout.height + row.compoundPaddingTop + row.compoundPaddingBottom
                    assertTrue("$name needs $needed px and has ${row.height}", row.height >= needed)
                }
                assertTrue("$name is off screen", row.getGlobalVisibleRect(visible))
                assertEquals("$name is cut off", row.height, visible.height())
                assertTrue("$name ends below the window", visible.bottom <= window.height)
            }
        }

    private fun swipe(view: Int, action: ViewAction) {
        onView(withId(view)).inRoot(isDialog()).perform(action)
        repeat(20) { idle() }
    }

    private fun view(sheet: ShareBottomSheetDialog, id: Int): View =
        (sheet.requireDialog() as BottomSheetDialog).findViewById(id)!!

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
