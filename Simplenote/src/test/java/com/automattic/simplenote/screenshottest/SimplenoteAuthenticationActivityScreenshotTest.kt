package com.automattic.simplenote.screenshottest

import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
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
 * Goldens for the first sign-in screen. The Simperium library owns its layout, and the app gives it Simplenote's
 * logo, colors and text by overriding the library's resources by name. App code never references those overrides,
 * so they look unused; without them the screen shows Simperium's own logo, gray buttons and subtitle.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class SimplenoteAuthenticationActivityScreenshotTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun light() = capture(darkMode = false, goldenName = "authentication_activity_light")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun dark() = capture(darkMode = true, goldenName = "authentication_activity_dark")

    private fun capture(darkMode: Boolean, goldenName: String) {
        ScreenshotHarness.launchSettled(SimplenoteAuthenticationActivity::class.java, AppStyle.DEFAULT, darkMode)
            .use { scenario ->
                scenario.onActivity { activity ->
                    activity.window.decorView.captureRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
                }
            }
    }
}
