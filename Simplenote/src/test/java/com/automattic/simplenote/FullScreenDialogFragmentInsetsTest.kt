package com.automattic.simplenote

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The full-screen dialog is added to android.R.id.content over the editor, outside the editor's own
 * inset handling, so it must keep its toolbar below the status bar and its content clear of the
 * navigation bar by itself.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [29, 35])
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

    @Test
    fun overlayBesideTheEditorGetsTheBottomInsetTheEditorTakes() {
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
        val activity = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create().start().get()
        val dialog = showDialog(activity)
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        assertSame(activity.findViewById(R.id.note_editor_root), content.getChildAt(0))
        val navigationBar = activity.dp(NAVIGATION_BAR_DP)

        ViewCompat.dispatchApplyWindowInsets(
            content,
            systemInsets(activity.dp(24), navigationBars = Insets.of(0, 0, 0, navigationBar))
        )
        layOut(content, WIDTH, HEIGHT)

        assertEquals(navigationBar, activity.findViewById<View>(R.id.main_parent_view).paddingBottom)
        val dialogContent = dialog.requireView().findViewById<View>(R.id.full_screen_dialog_fragment_content)
        assertEquals(navigationBar, dialogContent.paddingBottom)
    }

    @Test
    fun overlayInTheNotesDrawerIsNotInsetTwice() {
        ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false).use {
            it.onActivity { activity ->
                activity.setContentView(R.layout.activity_notes)
                val dialog = showDialog(activity, R.id.drawer_layout)
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                val statusBar = activity.dp(24)
                val navigationBar = activity.dp(NAVIGATION_BAR_DP)

                ViewCompat.dispatchApplyWindowInsets(
                    content,
                    systemInsets(statusBar, navigationBars = Insets.of(0, 0, 0, navigationBar))
                )
                layOut(content, WIDTH, HEIGHT)

                val root = dialog.requireView()
                val toolbar = root.findViewById<View>(R.id.full_screen_dialog_fragment_toolbar)
                assertEquals(statusBar, toolbar.boundsIn(content).top)
                assertEquals(0, toolbar.paddingTop)
                val contentFrame = root.findViewById<ViewGroup>(R.id.full_screen_dialog_fragment_content)
                assertEquals(HEIGHT - navigationBar, contentFrame.getChildAt(0).boundsIn(content).bottom)
            }
        }
    }

    private fun showDialog(
        activity: FragmentActivity,
        container: Int = android.R.id.content
    ): FullScreenDialogFragment {
        val dialog = FullScreenDialogFragment.Builder(activity)
            .setContent(TestContentFragment::class.java, null)
            .setViewContainer(container)
            .build()
        dialog.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
        activity.supportFragmentManager.executePendingTransactions()
        return dialog
    }

    private fun assertOverlayClear(navigationBarDp: Insets, width: Int, height: Int) {
        ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false).use {
            it.onActivity { activity ->
                val root = showDialog(activity).requireView()
                val statusBar = activity.dp(24)
                val navigationBar = Insets.of(
                    activity.dp(navigationBarDp.left),
                    0,
                    activity.dp(navigationBarDp.right),
                    activity.dp(navigationBarDp.bottom)
                )

                ViewCompat.dispatchApplyWindowInsets(root, systemInsets(statusBar, navigationBars = navigationBar))
                layOut(root, width, height)

                val toolbarView = root.findViewById<View>(R.id.full_screen_dialog_fragment_toolbar)
                val toolbar = toolbarView.boundsIn(root)
                assertEquals("the toolbar should paint the status bar strip", 0, toolbar.top)
                assertTrue("toolbar content is under the status bar", toolbarView.paddingTop >= statusBar)
                assertTrue(toolbar.height() >= statusBar + activity.dp(56))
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
