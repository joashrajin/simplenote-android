package com.automattic.simplenote.screenshottest

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.authentication.SimplenoteSignupActivity
import com.automattic.simplenote.compose.AuthTags
import com.automattic.simplenote.utils.RestoredNotes
import com.github.takahirom.roborazzi.captureRoboImage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Goldens for the first login screen with its toolbar: empty, where the email button is disabled, and with an address
 * typed, in light and dark Default and Black. The other pictures each cover one difference.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class SignInScreenshotTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @After
    fun tearDown() {
        RestoredNotes.forget(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun lightDefault() = capture("light_default")

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkDefault() = capture("dark_default", darkMode = true)

    @Test
    fun lightBlackTyped() = capture("light_black_typed", style = AppStyle.BLACK, email = EMAIL)

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkBlackTyped() = capture("dark_black_typed", style = AppStyle.BLACK, darkMode = true, email = EMAIL)

    @Test
    fun restoredNotesWaiting() {
        RestoredNotes.keep(ApplicationProvider.getApplicationContext(), EMAIL)
        capture("restored_notes")
    }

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
        email: String? = null,
    ) {
        val login = Intent(ApplicationProvider.getApplicationContext(), SimplenoteSignupActivity::class.java)
            .putExtra(SimplenoteSignupActivity.KEY_IS_LOGIN, true)
        ScreenshotHarness.launchSettled<SimplenoteSignupActivity>(login, style, darkMode).use { scenario ->
            if (email != null) {
                composeRule.onNodeWithTag(AuthTags.EMAIL).performTextInput(email)
                ScreenshotHarness.settle()
            }
            composeRule.waitForIdle()
            scenario.onActivity { activity ->
                activity.window.decorView.captureRoboImage(ScreenshotHarness.goldenFilePath("signin_$name"))
            }
        }
    }

    private companion object {
        const val EMAIL = "you@example.com"
    }
}
