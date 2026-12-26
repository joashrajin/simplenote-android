package com.automattic.simplenote.screenshottest

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.automattic.simplenote.PreferencesActivity
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.repositories.PreferencesRepository
import com.github.takahirom.roborazzi.captureRoboImage
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager

/**
 * Goldens for the whole Settings screen, signed in with a passcode on. The window is tall enough for every row.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = TALL)
class SettingsScreenshotTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    // The rule's clock draws the composition; without it, whether it draws depends on the tests run before
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val user = mock<User> { on { email } doReturn "user@example.com" }
        ScreenshotDataOverrides.simperium = mock<Simperium> { on { this.user } doReturn user }
        val synced = mock<Preferences> { on { analyticsEnabled } doReturn true }
        ScreenshotDataOverrides.preferencesRepository = mock<PreferencesRepository> {
            on { openAnalyticsChoice() } doReturn true
            on { analyticsEnabledSnapshot() } doReturn true
        }
        ScreenshotDataOverrides.preferencesBucket = mock<Bucket<Preferences>> { on { get(any()) } doReturn synced }
    }

    @After
    fun tearDown() {
        ScreenshotDataOverrides.simperium = null
        ScreenshotDataOverrides.preferencesBucket = null
        ScreenshotDataOverrides.preferencesRepository = null
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    @Test
    fun lightDefault() = capture(AppStyle.DEFAULT, darkMode = false, goldenName = "settings_light_default")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkDefault() = capture(AppStyle.DEFAULT, darkMode = true, goldenName = "settings_dark_default")

    @Test
    fun lightBlack() = capture(AppStyle.BLACK, darkMode = false, goldenName = "settings_light_black")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkBlack() = capture(AppStyle.BLACK, darkMode = true, goldenName = "settings_dark_black")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkMatrix() = capture(AppStyle.MATRIX, darkMode = true, goldenName = "settings_dark_matrix")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkSepia() = capture(AppStyle.SEPIA, darkMode = true, goldenName = "settings_dark_sepia")

    @Test
    @Config(qualifiers = TALL_LARGE)
    fun largeLightDefault() =
        capture(AppStyle.DEFAULT, darkMode = false, goldenName = "settings_large_light_default")

    private fun capture(style: AppStyle, darkMode: Boolean, goldenName: String) {
        ScreenshotHarness.applyStyle(style, darkMode)
        // The harness installs a lock without a passcode, so the locked one has to go in after it.
        AppLockManager.getInstance().setCurrentAppLock(mock<AbstractAppLock> { on { isPasswordLocked() } doReturn true })
        ActivityScenario.launch(PreferencesActivity::class.java).use { scenario ->
            ScreenshotHarness.settle()
            compose.waitForIdle()
            scenario.onActivity { activity ->
                activity.window.decorView.captureRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
            }
        }
    }
}

private const val TALL = "w360dp-h2000dp-xhdpi"
private const val TALL_LARGE = "w800dp-h2000dp-large-mdpi"
