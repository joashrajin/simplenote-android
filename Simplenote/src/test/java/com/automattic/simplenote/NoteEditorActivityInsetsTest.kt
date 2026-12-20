package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.boundsIn
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.dp
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.layOut
import com.automattic.simplenote.utils.SystemBarInsetsTestSupport.systemInsets
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Dispatches system-bar and IME insets to the editor's root and checks that the toolbar and the
 * search match bar are laid out clear of the navigation bar, wherever the bar sits.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [29, 35])
class NoteEditorActivityInsetsTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun searchMatchBarSitsAboveBottomNavigationBar() {
        val activity = launch(withSearchMatches = true)
        val root = activity.findViewById<View>(R.id.note_editor_root)
        val navigationBar = activity.dp(48)

        ViewCompat.dispatchApplyWindowInsets(
            root,
            systemInsets(activity.dp(24), navigationBars = Insets.of(0, 0, 0, navigationBar))
        )
        layOut(root, WIDTH, HEIGHT)

        val bar = activity.findViewById<View>(R.id.search_match_bar).boundsIn(root)
        assertTrue(
            "match bar bottom ${bar.bottom} overlaps the navigation bar",
            bar.bottom <= HEIGHT - navigationBar
        )
        assertTrue(bar.height() > 0)
    }

    @Test
    @Config(sdk = [35])
    fun keyboardPadsPagerAndMatchBarOnceByTheLargerInset() {
        val activity = launch(withSearchMatches = true)
        val root = activity.findViewById<View>(R.id.note_editor_root)
        val navigationBar = activity.dp(48)
        val keyboard = activity.dp(300)

        ViewCompat.dispatchApplyWindowInsets(
            root,
            systemInsets(activity.dp(24), navigationBars = Insets.of(0, 0, 0, navigationBar), ime = keyboard)
        )
        layOut(root, WIDTH, HEIGHT)

        assertEquals(keyboard, activity.findViewById<View>(R.id.main_parent_view).paddingBottom)
        assertEquals(0, activity.findViewById<View>(R.id.pager).paddingBottom)
        val bar = activity.findViewById<View>(R.id.search_match_bar).boundsIn(root)
        assertTrue("match bar bottom ${bar.bottom} is under the keyboard", bar.bottom <= HEIGHT - keyboard)
    }

    @Test
    fun toolbarStaysClearOfRightNavigationBar() {
        val activity = launch()
        val root = activity.findViewById<View>(R.id.note_editor_root)
        val navigationBar = activity.dp(48)

        ViewCompat.dispatchApplyWindowInsets(
            root,
            systemInsets(activity.dp(24), navigationBars = Insets.of(0, 0, navigationBar, 0))
        )
        layOut(root, HEIGHT, WIDTH)

        val toolbar = activity.findViewById<View>(R.id.toolbar).boundsIn(root)
        assertTrue(
            "toolbar right ${toolbar.right} is under the navigation bar",
            toolbar.right <= HEIGHT - navigationBar
        )
        val content = activity.findViewById<View>(R.id.pager).boundsIn(root)
        assertTrue(content.right <= HEIGHT - navigationBar)
    }

    @Test
    fun toolbarStaysClearOfLeftNavigationBar() {
        val activity = launch()
        val root = activity.findViewById<View>(R.id.note_editor_root)
        val navigationBar = activity.dp(48)

        ViewCompat.dispatchApplyWindowInsets(
            root,
            systemInsets(activity.dp(24), navigationBars = Insets.of(navigationBar, 0, 0, 0))
        )
        layOut(root, HEIGHT, WIDTH)

        val toolbar = activity.findViewById<View>(R.id.toolbar).boundsIn(root)
        assertTrue("toolbar left ${toolbar.left} is under the navigation bar", toolbar.left >= navigationBar)
        assertTrue(activity.findViewById<View>(R.id.pager).boundsIn(root).left >= navigationBar)
    }

    @Test
    @Config(sdk = [35])
    fun toolbarStaysClearOfSideCutoutUnderGestureNavigation() {
        val activity = launch()
        val root = activity.findViewById<View>(R.id.note_editor_root)
        val cutout = activity.dp(32)
        val insets = WindowInsetsCompat.Builder(systemInsets(0, navigationBars = Insets.of(0, 0, 0, 0)))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(cutout, 0, 0, 0))
            .build()

        ViewCompat.dispatchApplyWindowInsets(root, insets)
        layOut(root, HEIGHT, WIDTH)

        assertTrue(activity.findViewById<View>(R.id.toolbar).boundsIn(root).left >= cutout)
        assertTrue(activity.findViewById<View>(R.id.pager).boundsIn(root).left >= cutout)
    }

    @Test
    fun snackbarKeepsClearOfASideNavigationBarOnce() {
        val activity = launch()
        val root = activity.findViewById<View>(R.id.note_editor_root)
        val navigationBar = activity.dp(48)
        val insets = systemInsets(activity.dp(24), navigationBars = Insets.of(0, 0, navigationBar, 0))
        ViewCompat.dispatchApplyWindowInsets(root, insets)
        layOut(root, HEIGHT, WIDTH)

        // The editor shows its snackbars from inside the pager, so they are added to the root.
        val bottomBar = Snackbar.make(activity.findViewById(R.id.pager), "Link copied", Snackbar.LENGTH_INDEFINITE)
        bottomBar.show()
        try {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            val snackbar = (root as ViewGroup).getChildAt(root.childCount - 1)
            ViewCompat.dispatchApplyWindowInsets(root, insets)
            layOut(root, HEIGHT, WIDTH)

            // The root's padding already keeps the snackbar off the bar: the gap on the bar's side matches the other.
            val bounds = snackbar.boundsIn(root)
            assertEquals(bounds.left, HEIGHT - navigationBar - bounds.right)
        } finally {
            bottomBar.dismiss()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        }
    }

    private fun launch(withSearchMatches: Boolean = false): NoteEditorActivity {
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
        if (withSearchMatches) {
            intent.putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 3 3 7 2 4 10 14")
        }
        return Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create().get()
    }

    private companion object {
        const val WIDTH = 1080
        const val HEIGHT = 2280
    }
}
