package org.wordpress.passcodelock

import android.app.Activity
import android.app.Application
import android.content.Intent
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.compose.PasscodeScreenTags
import com.automattic.simplenote.screenshottest.AppStyle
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Goldens for the Compose passcode screens across unlock, manage-password (step progress and inline
 * error), custom styles, landscape orientation, and 200% font scale.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class PasscodeScreensScreenshotTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Before
    fun setUp() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    @After
    fun tearDown() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        AppLockManager.getInstance().setCurrentAppLock(null)
    }

    @Test
    fun unlockLight() = capture(
        intent = Intent(ApplicationProvider.getApplicationContext(), PasscodeUnlockActivity::class.java),
        goldenName = "passcode_unlock_light",
        enteredDigits = listOf("1", "2"),
    )

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun unlockDark() = capture(
        intent = Intent(ApplicationProvider.getApplicationContext(), PasscodeUnlockActivity::class.java),
        goldenName = "passcode_unlock_dark",
        darkMode = true,
        enteredDigits = listOf("1", "2"),
    )

    @Test
    fun managePasswordLight() = capture(
        intent = changePasswordIntent(),
        goldenName = "passcode_manage_password_light",
    )

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun managePasswordDark() = capture(
        intent = changePasswordIntent(),
        goldenName = "passcode_manage_password_dark",
        darkMode = true,
    )

    @Test
    fun confirmMismatchErrorLight() = capture(
        intent = enablePasscodeIntent(),
        goldenName = "passcode_confirm_mismatch_light",
        enteredDigits = listOf("1", "2", "3", "4", "5", "6", "7", "8"),
    )

    @Test
    fun styleSepia() = capture(
        intent = enablePasscodeIntent(),
        goldenName = "passcode_style_sepia",
        style = AppStyle.SEPIA,
        enteredDigits = listOf("1", "2"),
    )

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun styleMatrixDark() = capture(
        intent = enablePasscodeIntent(),
        goldenName = "passcode_style_matrix_dark",
        style = AppStyle.MATRIX,
        darkMode = true,
        enteredDigits = listOf("1", "2"),
    )

    @Test
    @Config(qualifiers = "w740dp-h360dp-land-xhdpi")
    fun landscapeLight() = capture(
        intent = enablePasscodeIntent(),
        goldenName = "passcode_landscape_light",
        enteredDigits = listOf("1", "2", "3", "4", "5", "6", "7", "8"),
    )

    @Test
    fun doubleFontScaleLight() {
        RuntimeEnvironment.setFontScale(2f)
        capture(
            intent = enablePasscodeIntent(),
            goldenName = "passcode_double_font_scale_light",
            enteredDigits = listOf("1", "2", "3", "4", "5", "6", "7", "8"),
        )
    }

    private fun enablePasscodeIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext(), PasscodeManagePasswordActivity::class.java)
            .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, PasscodeSettingsController.ENABLE_PASSLOCK)

    private fun changePasswordIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext(), PasscodeManagePasswordActivity::class.java)
            .putExtra(PasscodeManagePasswordActivity.KEY_TYPE, PasscodeSettingsController.CHANGE_PASSWORD)
            .putExtra(
                AbstractPasscodeKeyboardActivity.KEY_MESSAGE,
                ApplicationProvider.getApplicationContext<Application>()
                    .getString(R.string.passcode_enter_old_passcode),
            )

    private fun capture(
        intent: Intent,
        goldenName: String,
        style: AppStyle = AppStyle.DEFAULT,
        darkMode: Boolean = false,
        enteredDigits: List<String> = emptyList(),
    ) {
        ScreenshotHarness.applyStyle(style, darkMode)
        val application = ApplicationProvider.getApplicationContext<Application>()
        val appLock = DefaultAppLock(application).apply { disableFingerprint() }
        AppLockManager.getInstance().setCurrentAppLock(appLock)

        ActivityScenario.launch<Activity>(intent).use { scenario ->
            composeRule.waitForIdle()
            enteredDigits.forEach { digit ->
                composeRule.onNodeWithTag(PasscodeScreenTags.digitTag(digit)).performClick()
            }
            composeRule.waitForIdle()
            ScreenshotHarness.settle()
            scenario.onActivity { activity ->
                activity.window.decorView.captureRoboImage(ScreenshotHarness.goldenFilePath(goldenName))
            }
        }
    }
}
