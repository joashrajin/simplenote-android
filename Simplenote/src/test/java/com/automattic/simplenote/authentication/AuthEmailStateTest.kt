package com.automattic.simplenote.authentication

import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.automattic.simplenote.compose.AuthTags
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What was typed into the email field stays through everything that rebuilds the screen. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class AuthEmailStateTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    // As on a phone. Outside touch mode Android gives the first field focus by itself.
    @Before
    fun useTouchMode() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }

    // The keyboard is never up in these tests, so a field without a hardware keyboard is not focused again.
    @Test
    fun theSignUpEmailSurvivesRecreationAndNoKeyboardIsBroughtUp() {
        launchSignUp().use { scenario ->
            typeEmail()

            scenario.recreate()

            field().assertTextContains(EMAIL).assertIsNotFocused()
        }
    }

    @Test
    @Config(qualifiers = "+keysexposed-qwerty")
    fun withAHardwareKeyboardFocusIsStillThereAfterTheScreenIsRebuilt() {
        rebuildSignUp()

        field().assertTextContains(EMAIL).assertIsFocused()
    }

    @Test
    fun aKeyboardAttachedWithTheRebuildGetsTheFocus() {
        rebuildSignUp(between = { RuntimeEnvironment.setQualifiers("+keysexposed-qwerty") })

        field().assertTextContains(EMAIL).assertIsFocused()
    }

    @Test
    @Config(qualifiers = "+keysexposed-qwerty")
    fun aKeyboardDetachedWithTheRebuildLeavesTheFieldWithoutFocus() {
        rebuildSignUp(between = { RuntimeEnvironment.setQualifiers("+keyssoft-nokeys") })

        field().assertTextContains(EMAIL).assertIsNotFocused()
    }

    @Test
    fun theCursorStaysWhereItWasThroughRecreation() {
        launchSignUp().use { scenario ->
            typeEmail()
            field().performTextInputSelection(TextRange(3))
            ScreenshotHarness.settle()

            scenario.recreate()

            field().assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(3)))
        }
    }

    @Test
    fun theSignUpEmailSurvivesTheProcess() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        val first = Robolectric.buildActivity(SimplenoteSignupActivity::class.java).setup()
        typeEmail()
        val saved = Bundle()
        first.saveInstanceState(saved).pause().stop().destroy()

        Robolectric.buildActivity(SimplenoteSignupActivity::class.java).setup(saved)

        field().assertTextContains(EMAIL)
    }

    @Test
    @Config(sdk = [23, 35], qualifiers = "+keysexposed-qwerty")
    fun goingBackFromTheConfirmationShowsTheEmailWithoutFocus() {
        launchSignUp().use { scenario ->
            typeEmail()
            scenario.onActivity { activity -> activity.showConfirmation() }
            ScreenshotHarness.settle()

            scenario.recreate()
            scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
            ScreenshotHarness.settle()

            field().assertTextContains(EMAIL).assertIsNotFocused()
        }
    }

    @Test
    @Config(qualifiers = "+keysexposed-qwerty")
    fun theLogInEmailAndFocusSurviveRecreation() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        val login = Intent(ApplicationProvider.getApplicationContext(), SimplenoteSignupActivity::class.java)
            .putExtra(SimplenoteSignupActivity.KEY_IS_LOGIN, true)
        ActivityScenario.launch<SimplenoteSignupActivity>(login).use { scenario ->
            ScreenshotHarness.settle()
            typeEmail()

            scenario.recreate()

            field().assertTextContains(EMAIL).assertIsFocused()
        }
    }

    private fun launchSignUp(): ActivityScenario<SimplenoteSignupActivity> =
        ScreenshotHarness.launchSettled(SimplenoteSignupActivity::class.java, AppStyle.DEFAULT, darkMode = false)

    private fun rebuildSignUp(between: () -> Unit = {}) {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        val first = Robolectric.buildActivity(SimplenoteSignupActivity::class.java).setup()
        typeEmail()
        val saved = Bundle()
        first.saveInstanceState(saved)
        // Taking the screen down takes the focus away, after the state was saved.
        first.get().window.decorView.clearFocus()
        first.pause().stop().destroy()
        between()

        Robolectric.buildActivity(SimplenoteSignupActivity::class.java).setup(saved)
        ScreenshotHarness.settle()
    }

    // What a request that went through does.
    private fun SimplenoteSignupActivity.showConfirmation() {
        val fragment = supportFragmentManager.findFragmentByTag(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG)
        MagicLinkableFragment::class.java
            .getDeclaredMethod("showConfirmationScreen", String::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(fragment, EMAIL, true)
    }

    private fun typeEmail() {
        field().performClick()
        field().performTextInput(EMAIL)
        ScreenshotHarness.settle()
    }

    private fun field() = composeRule.onNodeWithTag(AuthTags.EMAIL)

    private companion object {
        const val EMAIL = "ada@example.com"
    }
}
