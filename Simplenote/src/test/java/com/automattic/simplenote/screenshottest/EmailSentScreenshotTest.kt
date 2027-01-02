package com.automattic.simplenote.screenshottest

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.authentication.MagicLinkableFragment
import com.automattic.simplenote.authentication.SimplenoteSignupActivity
import com.automattic.simplenote.viewmodels.SignupUiState
import com.automattic.simplenote.viewmodels.SignupViewModel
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

/**
 * Goldens for the screen after signing up, which says that an email is on its way: light and dark Default and Black,
 * and one for each difference from those.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class EmailSentScreenshotTest {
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
    fun sentAgain() = capture("sent_again", sentAgain = true)

    @Test
    @Config(qualifiers = "w800dp-h1280dp-large-mdpi")
    fun largeScreen() = capture("large_screen")

    @Test
    @Config(qualifiers = "w360dp-h1200dp-xhdpi")
    fun doubleFontSize() {
        RuntimeEnvironment.setFontScale(2f)
        capture("double_font_size")
    }

    private fun capture(
        name: String,
        style: AppStyle = AppStyle.DEFAULT,
        darkMode: Boolean = false,
        sentAgain: Boolean = false,
    ) {
        ScreenshotHarness.launchSettled(SimplenoteSignupActivity::class.java, style, darkMode).use { scenario ->
            scenario.onActivity { it.showConfirmation() }
            ScreenshotHarness.settle()
            if (sentAgain) {
                scenario.onActivity { it.deliver(SignupUiState.Success(EMAIL)) }
                ScreenshotHarness.settle()
            }
            composeRule.waitForIdle()
            scenario.onActivity { activity ->
                activity.window.decorView.captureRoboImage(ScreenshotHarness.goldenFilePath("email_sent_$name"))
            }
        }
    }

    // What a sign-up that went through does.
    private fun SimplenoteSignupActivity.showConfirmation() {
        val fragment = supportFragmentManager.findFragmentByTag(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG)
        MagicLinkableFragment::class.java
            .getDeclaredMethod("showConfirmationScreen", String::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(fragment, EMAIL, true)
    }

    // The answer to sending the email again.
    @Suppress("UNCHECKED_CAST")
    private fun SimplenoteSignupActivity.deliver(state: SignupUiState) {
        val fragment = supportFragmentManager.findFragmentByTag(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG)!!
        val liveData = SignupViewModel::class.java.getDeclaredField("_signupUiState")
            .apply { isAccessible = true }
            .get(ViewModelProvider(fragment)[SignupViewModel::class.java]) as MutableLiveData<SignupUiState>
        liveData.value = state
    }

    private companion object {
        const val EMAIL = "you@example.com"
    }
}
