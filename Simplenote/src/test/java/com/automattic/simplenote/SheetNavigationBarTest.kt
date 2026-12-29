package com.automattic.simplenote

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.boundsIn
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * A tablet with three-button navigation, where the system gives every window the insets of a real bar. Material pads a
 * sheet clear of the bar only after its first layout, while the sheet is already on its way up, and then leaves it
 * that much too low. So the sheet area has to end above the bar before the sheet is laid out.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = "w1280dp-h800dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SheetNavigationBarTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var navigationBeforeTest: Any

    @Before
    fun showThreeButtonNavigation() {
        holdSheetAnimations()
        navigationBeforeTest = navigation("getNavigationBarBehavior")
        val threeButtons = systemUi().getField("THREE_BUTTON_NAVIGATION").apply { isAccessible = true }.get(null)
        navigation("setNavigationBarBehavior", requireNotNull(threeButtons))
    }

    // The setting outlives the test, and would move the sheets of the screenshot tests that run after it.
    @After
    fun restoreNavigation() {
        navigation("setNavigationBarBehavior", navigationBeforeTest)
    }

    // Robolectric keeps SystemUi to its own package, so it is reached by reflection.
    private fun systemUi() = Class.forName("org.robolectric.shadows.SystemUi")

    private fun navigation(method: String, vararg behavior: Any): Any {
        val display = systemUi().getMethod("systemUiForDefaultDisplay").apply { isAccessible = true }.invoke(null)
        val parameters = behavior.map { Class.forName("org.robolectric.shadows.SystemUi\$NavigationBarBehavior") }
        val call = systemUi().getMethod(method, *parameters.toTypedArray()).apply { isAccessible = true }
        return call.invoke(display, *behavior) ?: Unit
    }

    @Test
    fun theShareSheetOpensWithItsLastRowAboveTheBar() = assertOpensAboveTheBar { activity ->
        ShareBottomSheetDialog().also { it.show(activity.supportFragmentManager, note()) }
    }

    @Test
    fun theHistorySheetOpensWithItsButtonsAboveTheBar() = assertOpensAboveTheBar { activity ->
        HistoryBottomSheetDialog().also { it.show(activity.supportFragmentManager, note()) }
    }

    private fun assertOpensAboveTheBar(show: (TagsActivity) -> BottomSheetDialogFragment) {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val sheet = show(activity)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

                val dialog = sheet.requireDialog() as BottomSheetDialog
                val decor = requireNotNull(dialog.window).decorView
                val bar = requireNotNull(ViewCompat.getRootWindowInsets(decor))
                    .getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                assertTrue("the window has no navigation bar", bar > 0)
                val frame = dialog.findViewById<ViewGroup>(com.google.android.material.R.id.design_bottom_sheet)!!
                // The view the fragment draws, which ends where its last row does
                val content: View = frame.children.last()
                assertTrue("the content is not laid out", content.height > 0)
                val bottom = content.boundsIn(decor).bottom
                val barTop = decor.height - bar
                assertTrue("the content ends at $bottom, behind the bar that starts at $barTop", bottom <= barTop)
                assertEquals("the sheet must not be padded for the bar as well", 0, frame.paddingBottom)
            }
        }
    }

    private fun note() = Note("sheet-bar-note").apply {
        setProperty(Note.PUBLISH_URL_PROPERTY, "4x9K2m")
        isPublished = true
    }
}
