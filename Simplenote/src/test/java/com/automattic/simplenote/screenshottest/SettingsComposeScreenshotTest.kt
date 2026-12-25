package com.automattic.simplenote.screenshottest

import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.automattic.simplenote.StyleActivity
import com.automattic.simplenote.compose.SettingsScreen
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.viewmodels.SettingsPasscodeState
import com.automattic.simplenote.viewmodels.SettingsUiState
import com.github.takahirom.roborazzi.captureRoboImage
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
 * The compose rule holds the progress spinner still: waiting for the looper to go idle would never end.
 */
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

    private fun capture(
        name: String,
        style: AppStyle = AppStyle.DEFAULT,
        darkMode: Boolean = false,
        state: SettingsUiState = EVERYTHING,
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
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            scenario.onActivity {
                composeView.captureRoboImage(ScreenshotHarness.goldenFilePath("settings_compose_$name"))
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

private const val TALL = "w360dp-h2000dp-xhdpi"
