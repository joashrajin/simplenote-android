package com.automattic.simplenote.screenshottest

import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.automattic.simplenote.ShortcutDialogFragment
import com.automattic.simplenote.StyleActivity
import com.automattic.simplenote.compose.ShortcutDialog
import com.automattic.simplenote.compose.SimplenoteTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Goldens for the Compose keyboard-shortcuts dialog. Each picture is the phone screen with the
 * dialog over it, covering the four shortcut sets in light and dark Default.
 */
@OptIn(ExperimentalRoborazziApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = TALL)
class ShortcutDialogScreenshotTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Test
    fun listLight() = capture(ShortcutDialogFragment.Mode.LIST, darkMode = false, "shortcut_dialog_list_light")

    @Test
    @Config(qualifiers = TALL_NIGHT)
    fun listDark() = capture(ShortcutDialogFragment.Mode.LIST, darkMode = true, "shortcut_dialog_list_dark")

    @Test
    fun allLight() = capture(ShortcutDialogFragment.Mode.ALL, darkMode = false, "shortcut_dialog_all_light")

    @Test
    @Config(qualifiers = TALL_NIGHT)
    fun allDark() = capture(ShortcutDialogFragment.Mode.ALL, darkMode = true, "shortcut_dialog_all_dark")

    @Test
    fun editorEditLight() =
        capture(ShortcutDialogFragment.Mode.EDITOR_EDIT, darkMode = false, "shortcut_dialog_editor_edit_light")

    @Test
    @Config(qualifiers = TALL_NIGHT)
    fun editorEditDark() =
        capture(ShortcutDialogFragment.Mode.EDITOR_EDIT, darkMode = true, "shortcut_dialog_editor_edit_dark")

    @Test
    fun editorPreviewLight() =
        capture(ShortcutDialogFragment.Mode.EDITOR_PREVIEW, darkMode = false, "shortcut_dialog_editor_preview_light")

    @Test
    @Config(qualifiers = TALL_NIGHT)
    fun editorPreviewDark() =
        capture(ShortcutDialogFragment.Mode.EDITOR_PREVIEW, darkMode = true, "shortcut_dialog_editor_preview_dark")

    private fun capture(mode: ShortcutDialogFragment.Mode, darkMode: Boolean, goldenName: String) {
        ScreenshotHarness.launchSettled(StyleActivity::class.java, AppStyle.DEFAULT, darkMode).use { scenario ->
            scenario.onActivity { activity ->
                val composeView = ComposeView(activity)
                activity.setContentView(composeView)
                composeView.setContent {
                    SimplenoteTheme {
                        ShortcutDialog(mode = mode, onDismiss = {})
                    }
                }
            }
            composeRule.waitForIdle()
            captureScreenRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
        }
    }
}

private const val TALL = "w360dp-h1400dp-xhdpi"
private const val TALL_NIGHT = "w360dp-h1400dp-night-xhdpi"
