package com.automattic.simplenote

import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import com.automattic.simplenote.FullScreenDialogFragmentUnitTest.TestContentFragment
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.boundsIn
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.dp
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.layOut
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.systemInsets
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The full-screen dialog is added to android.R.id.content over the editor, outside the editor's own
 * inset handling, so it must keep its toolbar below the status bar and its content clear of the
 * navigation bar by itself.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class FullScreenDialogFragmentInsetsTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun setUp() {
        TestContentFragment.reset()
    }

    @Test
    fun overlayKeepsToolbarAndContentClearOfBottomNavigationBar() {
        assertOverlayClear(Insets.of(0, 0, 0, NAVIGATION_BAR_DP), WIDTH, HEIGHT)
    }

    @Test
    fun overlayKeepsToolbarAndContentClearOfSideNavigationBar() {
        assertOverlayClear(Insets.of(0, 0, NAVIGATION_BAR_DP, 0), HEIGHT, WIDTH)
    }

    private fun assertOverlayClear(navigationBarDp: Insets, width: Int, height: Int) {
        ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false).use {
            it.onActivity { activity ->
                val dialog = FullScreenDialogFragment.Builder(activity)
                    .setContent(TestContentFragment::class.java, null)
                    .build()
                dialog.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
                activity.supportFragmentManager.executePendingTransactions()
                val root = dialog.requireView()
                val statusBar = activity.dp(24)
                val navigationBar = Insets.of(
                    activity.dp(navigationBarDp.left),
                    0,
                    activity.dp(navigationBarDp.right),
                    activity.dp(navigationBarDp.bottom)
                )

                ViewCompat.dispatchApplyWindowInsets(root, systemInsets(statusBar, navigationBars = navigationBar))
                layOut(root, width, height)

                val toolbar = root.findViewById<View>(R.id.full_screen_dialog_fragment_toolbar).boundsIn(root)
                assertTrue("toolbar top ${toolbar.top} is under the status bar", toolbar.top >= statusBar)
                assertTrue(toolbar.right <= width - navigationBar.right)
                val contentFrame = root.findViewById<ViewGroup>(R.id.full_screen_dialog_fragment_content)
                val content = contentFrame.getChildAt(0).boundsIn(root)
                assertTrue(
                    "content bottom ${content.bottom} is under the navigation bar",
                    content.bottom <= height - navigationBar.bottom
                )
                assertTrue(content.right <= width - navigationBar.right)
            }
        }
    }

    private companion object {
        const val NAVIGATION_BAR_DP = 48
        const val WIDTH = 1080
        const val HEIGHT = 2280
    }
}
