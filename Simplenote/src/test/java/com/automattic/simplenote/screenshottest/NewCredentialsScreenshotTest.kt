package com.automattic.simplenote.screenshottest

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.authentication.NewCredentialsActivity
import com.automattic.simplenote.compose.AuthTags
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
 * Goldens for the password log-in screen with its toolbar: empty, where Log In is disabled, and filled in, in light and
 * dark Default and Black. The other pictures each cover one difference, such as an account that is only named.
 *
 * A debug build fills a login in by itself, so every picture writes both fields.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = ScreenshotHarness.DEVICE)
class NewCredentialsScreenshotTest {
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
    fun lightBlackTyped() = capture("light_black_typed", style = AppStyle.BLACK, email = EMAIL, password = PASSWORD)

    @Test
    @Config(qualifiers = ScreenshotHarness.NIGHT)
    fun darkBlackTyped() =
        capture("dark_black_typed", style = AppStyle.BLACK, darkMode = true, email = EMAIL, password = PASSWORD)

    @Test
    fun lightRejected() = capture("light_rejected", email = "you@example", password = "123", done = true)

    @Test
    fun lightKnownAccount() = capture("light_known_account", email = EMAIL, isAccountNamed = true)

    @Test
    @Config(qualifiers = "w800dp-h1280dp-large-mdpi")
    fun largeScreen() = capture("large_screen")

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-xhdpi")
    fun landscapeAtDoubleFontSize() {
        RuntimeEnvironment.setFontScale(2f)
        capture("landscape_double_font_size")
    }

    private fun capture(
        name: String,
        style: AppStyle = AppStyle.DEFAULT,
        darkMode: Boolean = false,
        email: String = "",
        password: String = "",
        isAccountNamed: Boolean = false,
        done: Boolean = false,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, NewCredentialsActivity::class.java).putExtra("EXTRA_IS_LOGIN", true)
        if (isAccountNamed) {
            intent.putExtra(Intent.EXTRA_EMAIL, email)
            intent.putExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD, true)
        }
        ScreenshotHarness.launchSettled<NewCredentialsActivity>(intent, style, darkMode).use { scenario ->
            // Written without giving a field the focus, which would mark whichever one the focus then left.
            scenario.onActivity { activity ->
                if (!isAccountNamed) {
                    activity.form.email.setTextAndPlaceCursorAtEnd(email)
                }
                activity.form.password.setTextAndPlaceCursorAtEnd(password)
            }
            ScreenshotHarness.settle()
            if (done) {
                composeRule.onNodeWithTag(AuthTags.PASSWORD).performImeAction()
                ScreenshotHarness.settle()
            }
            composeRule.waitForIdle()
            scenario.onActivity { activity ->
                activity.window.decorView.captureRoboImage(ScreenshotHarness.goldenFilePath("credentials_$name"))
            }
        }
    }

    private companion object {
        const val EMAIL = "you@example.com"
        const val PASSWORD = "correct-horse"
    }
}
