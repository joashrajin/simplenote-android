package com.automattic.simplenote.screenshottest

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.automattic.simplenote.R
import com.automattic.simplenote.authentication.MagicLinkableFragment
import com.automattic.simplenote.authentication.SimplenoteSignupActivity
import com.automattic.simplenote.authentication.magiclink.MagicLinkAuthError
import com.automattic.simplenote.compose.AuthTags
import com.automattic.simplenote.viewmodels.CompleteMagicLinkViewModel
import com.automattic.simplenote.viewmodels.MagicLinkRequestUiState
import com.automattic.simplenote.viewmodels.MagicLinkUiState
import com.automattic.simplenote.viewmodels.RequestMagicLinkViewModel
import com.github.takahirom.roborazzi.captureRoboImage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Goldens for the screen that takes the emailed code: light and dark Default and Black, and one for each difference
 * from those.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class CodeScreenshotTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    // As on a phone, where nothing is focused until it is tapped.
    @Before
    fun useTouchMode() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }

    @Test
    fun lightDefault() = capture("light_default")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkDefault() = capture("dark_default", darkMode = true)

    @Test
    fun lightBlackTyped() = capture("light_black_typed", style = AppStyle.BLACK, code = CODE)

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkBlackTyped() = capture("dark_black_typed", style = AppStyle.BLACK, darkMode = true, code = CODE)

    @Test
    fun wrongCode() = capture("wrong_code", code = CODE) {
        completeState().value = MagicLinkUiState.Error(
            authError = MagicLinkAuthError.INVALID_CODE,
            messageRes = R.string.magic_link_complete_login_invalid_code_error_message,
        )
    }

    @Test
    fun newCodeSent() = capture("new_code_sent") { resendState().value = MagicLinkRequestUiState.Success(EMAIL) }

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
        code: String? = null,
        answer: (SimplenoteSignupActivity.() -> Unit)? = null,
    ) {
        val login = Intent(ApplicationProvider.getApplicationContext(), SimplenoteSignupActivity::class.java)
            .putExtra(SimplenoteSignupActivity.KEY_IS_LOGIN, true)
        ScreenshotHarness.launchSettled<SimplenoteSignupActivity>(login, style, darkMode).use { scenario ->
            scenario.onActivity { it.showCodeScreen() }
            ScreenshotHarness.settle()
            if (code != null) {
                composeRule.onNodeWithTag(AuthTags.CODE).performTextInput(code)
                ScreenshotHarness.settle()
            }
            if (answer != null) {
                scenario.onActivity { it.answer() }
                ScreenshotHarness.settle()
            }
            composeRule.waitForIdle()
            scenario.onActivity { activity ->
                activity.window.decorView.captureRoboImage(ScreenshotHarness.goldenFilePath("code_$name"))
            }
        }
    }

    private fun SimplenoteSignupActivity.shownFragment() =
        supportFragmentManager.findFragmentByTag(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG)!!

    // What asking for a code that went through does.
    private fun SimplenoteSignupActivity.showCodeScreen() {
        MagicLinkableFragment::class.java
            .getDeclaredMethod("showConfirmationScreen", String::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(shownFragment(), EMAIL, false)
    }

    @Suppress("UNCHECKED_CAST")
    private fun SimplenoteSignupActivity.completeState() =
        CompleteMagicLinkViewModel::class.java.getDeclaredField("_magicLinkUiState")
            .apply { isAccessible = true }
            .get(ViewModelProvider(shownFragment())[CompleteMagicLinkViewModel::class.java])
            as MutableLiveData<MagicLinkUiState>

    @Suppress("UNCHECKED_CAST")
    private fun SimplenoteSignupActivity.resendState() =
        RequestMagicLinkViewModel::class.java.getDeclaredField("_magicLinkRequestUiState")
            .apply { isAccessible = true }
            .get(ViewModelProvider(shownFragment())[RequestMagicLinkViewModel::class.java])
            as MutableLiveData<MagicLinkRequestUiState>

    private companion object {
        const val EMAIL = "you@example.com"
        const val CODE = "aB12C3"
    }
}
