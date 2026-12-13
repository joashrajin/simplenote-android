package com.automattic.simplenote

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.boundsIn
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.dp
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.layOut
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.systemInsets
import com.automattic.simplenote.utils.ThemeUtils
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * From API 35 the info sheet opens at half height in an edge-to-edge window. Its visible part must end above
 * the navigation bar, as it did when the sheet window still fitted the system bars, and the inset
 * must not also pad the bottom of the sheet itself.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InfoBottomSheetDialogInsetsTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun halfHeightSheetEndsAboveNavigationBar() {
        withSheetDispatched { sheetDialog, decor, _, navigationBar ->
            val coordinator = decor.findViewById<View>(com.google.android.material.R.id.coordinator)
            assertTrue(
                "sheet area ends at ${coordinator.boundsIn(decor).bottom}, under the navigation bar",
                coordinator.boundsIn(decor).bottom <= HEIGHT - navigationBar
            )
            val sheet = decor.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            assertEquals(0, sheet.paddingBottom)

            val frame = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            decor.draw(Canvas(frame))
            val surface = ThemeUtils.getColorFromAttribute(
                sheetDialog.requireDialog().context,
                R.attr.colorSurfaceContainerLow
            )
            assertEquals(
                "the strip under the sheet should take the sheet colour",
                Integer.toHexString(surface),
                Integer.toHexString(frame.getPixel(WIDTH / 2, HEIGHT - navigationBar / 2))
            )
        }
    }

    @Test
    @Config(sdk = [34])
    fun sheetWindowThatFitsTheBarsKeepsMaterialsInsetHandling() {
        withSheetDispatched { _, decor, statusBar, navigationBar ->
            val container = decor.findViewById<View>(com.google.android.material.R.id.container)
            assertTrue(container.fitsSystemWindows)
            assertEquals("Material's own fitting should pad the container", statusBar, container.paddingTop)
            assertEquals(navigationBar, container.paddingBottom)
        }
    }

    private fun withSheetDispatched(
        check: (sheetDialog: InfoBottomSheetDialog, decor: View, statusBar: Int, navigationBar: Int) -> Unit
    ) {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val sheetDialog = InfoBottomSheetDialog()
                sheetDialog.show(activity.supportFragmentManager, Note("info-note-1").apply { content = "Hello" })
                activity.supportFragmentManager.executePendingTransactions()
                shadowOf(Looper.getMainLooper()).idle()
                val decor = requireNotNull(sheetDialog.dialog?.window).decorView
                val statusBar = activity.dp(24)
                val navigationBar = activity.dp(48)

                ViewCompat.dispatchApplyWindowInsets(
                    decor,
                    systemInsets(statusBar, navigationBars = Insets.of(0, 0, 0, navigationBar))
                )
                layOut(decor, WIDTH, HEIGHT)
                check(sheetDialog, decor, statusBar, navigationBar)
            }
        }
    }

    private companion object {
        const val WIDTH = 1080
        const val HEIGHT = 2280
    }
}
