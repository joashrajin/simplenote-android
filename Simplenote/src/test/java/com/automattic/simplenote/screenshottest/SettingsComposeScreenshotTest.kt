package com.automattic.simplenote.screenshottest

import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.automattic.simplenote.StyleActivity
import com.automattic.simplenote.compose.SettingsScreen
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.viewmodels.DeleteAccountUiState
import com.automattic.simplenote.viewmodels.SettingsDialog
import com.automattic.simplenote.viewmodels.SettingsPasscodeState
import com.automattic.simplenote.viewmodels.SettingsUiState
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.wordpress.passcodelock.PasscodeSettingsController.FingerprintRow

/**
 * Goldens for the Compose settings screen, one picture of the whole screen per case, in a window tall enough for all
 * of it. Everything is shown in light and dark Default and Black; the other pictures each cover one difference.
 *
 * Each dialog picture is the phone screen with the dialog over it. The compose rule holds the progress spinner still: waiting for the looper to go idle would never end.
 */
@OptIn(ExperimentalRoborazziApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = TALL)
class SettingsComposeScreenshotTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Test
    fun lightDefault() = capture("light_default")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkDefault() = capture("dark_default", darkMode = true)

    @Test
    fun lightBlack() = capture("light_black", style = AppStyle.BLACK)

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkBlack() = capture("dark_black", style = AppStyle.BLACK, darkMode = true)

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkMatrix() = capture("dark_matrix", style = AppStyle.MATRIX, darkMode = true)

    @Test
    fun lightSepia() = capture("light_sepia", style = AppStyle.SEPIA)

    @Test
    fun signedOut() = capture(
        "signed_out",
        state = EVERYTHING.copy(
            isSignedIn = false,
            accountEmail = null,
            showSustainerIcon = false,
            passcode = SettingsPasscodeState(),
        ),
    )

    @Test
    fun transfersRunning() =
        capture("transfers_running", state = EVERYTHING.copy(isImportRunning = true, isExportRunning = true))

    @Test
    @Config(qualifiers = "w800dp-h1900dp-large-mdpi")
    fun largeScreen() = capture("large_screen")

    @Test
    @Config(qualifiers = "w360dp-h3000dp-mdpi")
    fun doubleFontSize() {
        RuntimeEnvironment.setFontScale(2f)
        capture(
            "double_font_size",
            state = EVERYTHING.copy(passcode = SettingsPasscodeState(true, FingerprintRow.NoneEnrolled)),
        )
    }

    @Test
    @Config(qualifiers = ScreenshotHarness.DEVICE)
    fun sortOrderDialog() =
        capture("dialog_sort_order", state = EVERYTHING.copy(openDialog = SettingsDialog.SORT_ORDER))

    @Test
    @Config(qualifiers = ScreenshotHarness.DEVICE)
    fun unsyncedNotesDialogLight() = capture(
        "dialog_unsynced_light_default",
        state = EVERYTHING.copy(openDialog = SettingsDialog.UNSYNCED_NOTES),
    )

    @Test
    @Config(qualifiers = NIGHT_PHONE)
    fun unsyncedNotesDialog() = capture(
        "dialog_unsynced_dark_black",
        style = AppStyle.BLACK,
        darkMode = true,
        state = EVERYTHING.copy(openDialog = SettingsDialog.UNSYNCED_NOTES),
    )

    @Test
    @Config(qualifiers = NIGHT_PHONE)
    fun deleteAccountDialog() = capture(
        "dialog_delete_account_dark_default",
        darkMode = true,
        deleteAccount = DeleteAccountUiState.Confirming("you@example.com"),
    )

    @Test
    @Config(qualifiers = ScreenshotHarness.DEVICE)
    fun deleteErrorDialog() = capture(
        "dialog_delete_error_light_sepia",
        style = AppStyle.SEPIA,
        deleteAccount = DeleteAccountUiState.Error(),
    )

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-xhdpi")
    fun unsyncedNotesDialogInShortLandscapeAtDoubleFontSize() {
        RuntimeEnvironment.setFontScale(2f)
        capture(
            "dialog_unsynced_landscape_double_font_size",
            state = EVERYTHING.copy(openDialog = SettingsDialog.UNSYNCED_NOTES),
        )
    }

    private fun capture(
        name: String,
        style: AppStyle = AppStyle.DEFAULT,
        darkMode: Boolean = false,
        state: SettingsUiState = EVERYTHING,
        deleteAccount: DeleteAccountUiState = DeleteAccountUiState.Idle,
    ) {
        ScreenshotHarness.launchSettled(StyleActivity::class.java, style, darkMode).use { scenario ->
            lateinit var composeView: ComposeView
            scenario.onActivity { activity ->
                composeView = ComposeView(activity)
                activity.setContentView(composeView)
                composeView.setContent {
                    SimplenoteTheme {
                        SettingsScreen(
                            uiState = state,
                            appLanguage = "System default",
                            onEvent = {},
                            onAction = {},
                            onNavigateUp = {},
                            deleteAccount = deleteAccount,
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            scenario.onActivity {
                val path = ScreenshotHarness.goldenFilePath("settings_compose_$name")
                // A dialog has a window of its own, which only a picture of the whole screen includes
                if (state.openDialog == null && deleteAccount == DeleteAccountUiState.Idle) {
                    composeView.captureRoboImage(path)
                } else {
                    captureScreenRoboImage(path)
                }
            }
        }
    }

    private companion object {
        val EVERYTHING = SettingsUiState(
            condensedList = true,
            sortOrder = PrefUtils.DATE_MODIFIED_DESCENDING,
            sortTagsAlphabetically = false,
            theme = 2,
            styleIndex = ThemeUtils.STYLE_DEFAULT,
            fontSize = 16,
            detectLinks = true,
            sustainerIcon = false,
            showSustainerIcon = true,
            analyticsEnabled = true,
            isSignedIn = true,
            accountEmail = "you@example.com",
            passcode = SettingsPasscodeState(true, FingerprintRow.Available(isChecked = true)),
        )
    }
}

private const val NIGHT_PHONE = "w360dp-h740dp-night-xhdpi"
private const val TALL = "w360dp-h2000dp-xhdpi"
