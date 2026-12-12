package com.automattic.simplenote.screenshottest

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import com.automattic.simplenote.StyleActivity
import com.automattic.simplenote.compose.AppearanceSettingsSection
import com.automattic.simplenote.compose.EditorSettingsSection
import com.automattic.simplenote.compose.NotesSettingsSection
import com.automattic.simplenote.compose.SettingsScreen
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.compose.TagsSettingsSection
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.viewmodels.SettingsUiState
import com.github.takahirom.roborazzi.captureRoboImage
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
 * Goldens for the Compose settings screen, part 1: the whole screen as it opens, and each of the
 * Notes, Tags, Appearance and Editor sections on its own, so rows below the fold are pinned too.
 * Same harness as SettingsComponentsScreenshotTest. Matrix: {light, dark} x {Default, Black}.
 *
 * The screen golden hides the sustainer row, as most people see it; the Appearance golden shows it.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class SettingsScreenScreenshotTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun lightDefault() = captureAll(AppStyle.DEFAULT, darkMode = false, suffix = "light_default")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkDefault() = captureAll(AppStyle.DEFAULT, darkMode = true, suffix = "dark_default")

    @Test
    fun lightBlack() = captureAll(AppStyle.BLACK, darkMode = false, suffix = "light_black")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkBlack() = captureAll(AppStyle.BLACK, darkMode = true, suffix = "dark_black")

    private fun captureAll(style: AppStyle, darkMode: Boolean, suffix: String) {
        val goldens: List<Pair<String, @Composable () -> Unit>> = listOf(
            "settings_screen_$suffix" to @Composable {
                SettingsScreen(
                    uiState = SAMPLE_STATE.copy(showSustainerIcon = false),
                    appLanguage = APP_LANGUAGE,
                    onEvent = {},
                    onAction = {},
                    onNavigateUp = {},
                )
            },
            "settings_screen_notes_$suffix" to @Composable { Section { NotesSettingsSection(SAMPLE_STATE, {}, {}) } },
            "settings_screen_tags_$suffix" to @Composable { Section { TagsSettingsSection(SAMPLE_STATE) {} } },
            "settings_screen_appearance_$suffix" to @Composable {
                Section { AppearanceSettingsSection(SAMPLE_STATE, APP_LANGUAGE, {}, {}) }
            },
            "settings_screen_editor_$suffix" to @Composable { Section { EditorSettingsSection(SAMPLE_STATE, {}, {}) } },
        )

        ScreenshotHarness.launchSettled(StyleActivity::class.java, style, darkMode).use { scenario ->
            lateinit var composeView: ComposeView
            scenario.onActivity { activity ->
                composeView = ComposeView(activity)
                activity.setContentView(composeView)
            }
            for ((goldenName, content) in goldens) {
                scenario.onActivity { composeView.setContent { SimplenoteTheme { content() } } }
                ScreenshotHarness.settle()
                scenario.onActivity { composeView.captureRoboImage(ScreenshotHarness.goldenFilePath(goldenName)) }
            }
        }
    }

    private companion object {
        // App language is passed in by the host; a fixed name keeps the goldens independent of the test locale.
        const val APP_LANGUAGE = "System default"

        // Condensed list on and detect links on, so each section shows a switch in both states.
        val SAMPLE_STATE = SettingsUiState(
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
        )
    }
}

@Composable
private fun Section(content: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        content()
    }
}
