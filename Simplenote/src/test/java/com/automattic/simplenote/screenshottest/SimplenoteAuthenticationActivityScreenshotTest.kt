package com.automattic.simplenote.screenshottest

import androidx.appcompat.app.AppCompatDelegate
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.github.takahirom.roborazzi.captureRoboImage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Goldens for the first sign-in screen. The Simperium library owns its layout, and the app gives it Simplenote's
 * logo, colors and text by overriding the library's resources by name. App code never references those overrides,
 * so they look unused; without them the screen shows Simperium's own logo, gray buttons and subtitle.
 */
@Category(ScreenshotTestCategory::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class SimplenoteAuthenticationActivityScreenshotTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val nightModeBefore = AppCompatDelegate.getDefaultNightMode()

    @After
    fun restoreNightMode() = AppCompatDelegate.setDefaultNightMode(nightModeBefore)

    @Test
    fun light() = capture(darkMode = false, goldenName = "authentication_activity_light")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun dark() = capture(darkMode = true, goldenName = "authentication_activity_dark")

    // Simperium's activity doesn't apply the app's theme setting itself, so it shows whatever night mode the last
    // themed screen left for the process. Another test in the same process would decide it here.
    private fun capture(darkMode: Boolean, goldenName: String) {
        AppCompatDelegate.setDefaultNightMode(
            if (darkMode) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
        ScreenshotHarness.launchSettled(SimplenoteAuthenticationActivity::class.java, AppStyle.DEFAULT, darkMode)
            .use { scenario ->
                scenario.onActivity { activity ->
                    activity.window.decorView.captureRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
                }
            }
    }
}
