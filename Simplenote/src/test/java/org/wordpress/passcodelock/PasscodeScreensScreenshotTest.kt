package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.github.takahirom.roborazzi.captureRoboImage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Goldens for the passcode keypad screens, launched with the theme the Simplenote manifest gives
 * them (Theme.Simplestyle.Passcode). The unlock captures have two digits entered so the pin field's
 * text rendering is pinned too; the manage captures are the change-passcode entry with its custom
 * prompt. Covers both light and dark modes.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class PasscodeScreensScreenshotTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        // Robolectric's BiometricManager defaults to BIOMETRIC_SUCCESS on API 30+; match the
        // golden's no-biometric baseline.
        val appLock = DefaultAppLock(application).apply { disableFingerprint() }
        AppLockManager.getInstance().setCurrentAppLock(appLock)
        // Earlier screenshot tests call ThemeUtils.setTheme, leaving AppCompatDelegate's
        // process-wide default night mode set (e.g. MODE_NIGHT_NO); reset so @Config(+night)
        // controls the passcode theme cleanly.
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    // AppLockManager and AppCompatDelegate default night mode are process-wide singletons;
    // reset both so state cannot leak into later tests in the same Robolectric process.
    @After
    fun tearDown() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    @Test
    fun unlockLight() = capture(
        Intent(ApplicationProvider.getApplicationContext(), PasscodeUnlockActivity::class.java),
        goldenName = "passcode_unlock_light",
        enteredDigits = listOf(R.id.button1, R.id.button2),
    )

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun unlockDark() = capture(
        Intent(ApplicationProvider.getApplicationContext(), PasscodeUnlockActivity::class.java),
        goldenName = "passcode_unlock_dark",
        enteredDigits = listOf(R.id.button1, R.id.button2),
    )

    @Test
    fun managePasswordLight() = capture(
        managePasswordIntent(),
        goldenName = "passcode_manage_password_light",
    )

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun managePasswordDark() = capture(
        managePasswordIntent(),
        goldenName = "passcode_manage_password_dark",
    )

    private fun managePasswordIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext(), PasscodeManagePasswordActivity::class.java)
            .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, PasscodePreferenceFragmentCompat.CHANGE_PASSWORD)
            .putExtra(
                AbstractPasscodeKeyboardActivity.KEY_MESSAGE,
                ApplicationProvider.getApplicationContext<Application>()
                    .getString(R.string.passcode_enter_old_passcode),
            )

    private fun capture(intent: Intent, goldenName: String, enteredDigits: List<Int> = emptyList()) {
        ActivityScenario.launch<Activity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                enteredDigits.forEach { activity.findViewById<View>(it).performClick() }
            }
            ScreenshotHarness.settle()
            scenario.onActivity { activity ->
                activity.window.decorView.captureRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
            }
        }
    }
}
