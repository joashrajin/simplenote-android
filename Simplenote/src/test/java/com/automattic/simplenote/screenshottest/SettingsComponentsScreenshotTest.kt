package com.automattic.simplenote.screenshottest

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import com.automattic.simplenote.R
import com.automattic.simplenote.StyleActivity
import com.automattic.simplenote.compose.SettingsActionRow
import com.automattic.simplenote.compose.SettingsCategoryHeader
import com.automattic.simplenote.compose.SettingsDestructiveRow
import com.automattic.simplenote.compose.SettingsSwitchRow
import com.automattic.simplenote.compose.SettingsValueRow
import com.automattic.simplenote.compose.SimplenoteTheme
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
 * Goldens for the shared settings rows, composed inside SimplenoteTheme in a themed activity the
 * same way ThemeSwatchScreenshotTest does it. One of each row, plus a disabled switch and a
 * summary, so the later settings screen PR starts from pinned rows. Matrix: {light, dark} x
 * {Default, Black}.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class SettingsComponentsScreenshotTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun lightDefault() = capture(AppStyle.DEFAULT, darkMode = false, goldenName = "settings_components_light_default")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkDefault() = capture(AppStyle.DEFAULT, darkMode = true, goldenName = "settings_components_dark_default")

    @Test
    fun lightBlack() = capture(AppStyle.BLACK, darkMode = false, goldenName = "settings_components_light_black")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkBlack() = capture(AppStyle.BLACK, darkMode = true, goldenName = "settings_components_dark_black")

    private fun capture(style: AppStyle, darkMode: Boolean, goldenName: String) {
        ScreenshotHarness.launchSettled(StyleActivity::class.java, style, darkMode).use { scenario ->
            lateinit var composeView: ComposeView
            scenario.onActivity { activity ->
                composeView = ComposeView(activity).apply { setContent { SimplenoteTheme { RowGallery() } } }
                activity.setContentView(composeView)
            }
            ScreenshotHarness.settle()
            scenario.onActivity {
                composeView.captureRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
            }
        }
    }
}

@Composable
private fun RowGallery() {
    Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        // Sections in preferences.xml order: Notes, ..., Account, Privacy.
        SettingsCategoryHeader(title = stringResource(R.string.notes))
        SettingsValueRow(title = stringResource(R.string.sort_order), value = "Newest modified date", onClick = {})
        SettingsCategoryHeader(title = stringResource(R.string.account))
        SettingsActionRow(title = stringResource(R.string.log_out), onClick = {}, summary = "you@example.com")
        SettingsDestructiveRow(title = stringResource(R.string.delete_account), onClick = {})
        SettingsCategoryHeader(title = stringResource(R.string.privacy))
        SettingsSwitchRow(title = stringResource(R.string.share_analytics), checked = true, onCheckedChange = {})
        SettingsSwitchRow(
            title = stringResource(R.string.share_analytics),
            checked = false,
            onCheckedChange = {},
            enabled = false,
        )
    }
}
