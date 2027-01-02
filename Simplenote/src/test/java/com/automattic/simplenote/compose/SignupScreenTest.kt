package com.automattic.simplenote.compose

import android.app.Application
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextDecoration
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignupScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val email = TextFieldState()
    private val signedUp = mutableListOf<String>()
    private var termsOpened = 0
    private var timesHidden = 0

    @Test
    fun signUpIsDisabledUntilTheEmailIsValid() {
        setScreen()
        action().assertIsNotEnabled()

        field().performTextInput("ada@example")
        action().assertIsNotEnabled()

        field().performTextInput(".com")
        action().assertIsEnabled()

        field().performTextReplacement("")
        action().assertIsNotEnabled()
    }

    @Test
    fun signUpPassesTheEmailAsTyped() {
        setScreen()
        field().performTextInput("ada@example.com")

        action().performClick()

        assertEquals(listOf("ada@example.com"), signedUp)
    }

    @Test
    fun spacesAroundTheAddressAreNotSent() {
        setScreen()
        field().performTextInput("  ada@example.com ")

        action().assertIsEnabled().performClick()

        assertEquals(listOf("ada@example.com"), signedUp)
    }

    @Test
    fun doneOnAValidAddressClosesTheKeyboardAndSignsUp() {
        setScreenWithKeyboard()
        field().performTextInput(" ada@example.com ")

        field().performImeAction()

        assertEquals(listOf("ada@example.com"), signedUp)
        assertEquals(1, timesHidden)
    }

    @Test
    fun doneOnAnInvalidAddressShowsTheErrorAndKeepsTheKeyboard() {
        setScreenWithKeyboard()
        field().performTextInput("ada@example")

        field().performImeAction()

        assertError(string(R.string.simperium_error_email))
        composeRule.onNodeWithText(string(R.string.simperium_error_email), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertEquals(emptyList<String>(), signedUp)
        assertEquals(0, timesHidden)
    }

    @Test
    fun editingTheAddressClearsTheError() {
        setScreen()
        field().performTextInput("ada@example")
        field().performImeAction()
        assertError(string(R.string.simperium_error_email))
        field().performTextInputSelection(TextRange(0))
        assertError(string(R.string.simperium_error_email))

        field().performTextInput("x")

        assertError(null)
        composeRule.onNodeWithText(string(R.string.simperium_error_email), useUnmergedTree = true).assertDoesNotExist()
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun anUndoBackToAValidAddressShowsNoError() {
        setScreen()
        field().performTextInput("ada@example.com")
        field().performTextReplacement("ada")
        field().performImeAction()
        assertError(string(R.string.simperium_error_email))

        composeRule.runOnIdle { email.undoState.undo() }

        composeRule.runOnIdle { assertEquals("ada@example.com", email.text.toString()) }
        assertError(null)
    }

    @Test
    fun doneOnAnEmptyFieldOnlyClosesTheKeyboard() {
        setScreenWithKeyboard()
        field().performTextInput("  ")

        field().performImeAction()

        assertError(null)
        assertEquals(emptyList<String>(), signedUp)
        assertEquals(1, timesHidden)
    }

    @Test
    fun movingOnFromAHalfTypedAddressShowsNoError() {
        setScreenForAHardwareKeyboard()
        field().performTextInput("ada")

        field().performKeyInput { pressKey(Key.Enter) }

        link().assertIsFocused()
        assertError(null)
    }

    @Test
    @Config(qualifiers = "+keysexposed-qwerty")
    fun aRebuildDoesNotMarkAHalfTypedAddress() {
        val tester = StateRestorationTester(composeRule)
        tester.setContent { Screen() }
        field().performClick()
        field().performTextInput("ada")

        tester.emulateSavedInstanceStateRestore()

        field().assertIsFocused()
        assertError(null)
    }

    @Test
    fun theErrorIsStillThereAfterARebuild() {
        val tester = StateRestorationTester(composeRule)
        tester.setContent { Screen() }
        field().performTextInput("ada")
        field().performImeAction()

        tester.emulateSavedInstanceStateRestore()

        assertError(string(R.string.simperium_error_email))
    }

    @Test
    fun theFieldAsksForAnEmailAddressFromAutofill() {
        setScreen()

        field().assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.EmailAddress))
        action().assertTextEquals(string(R.string.simperium_button_signup))
    }

    @Test
    fun theKeyboardIsForAnEmailAddressAndEndsWithDone() {
        setScreen()
        field().performClick()

        val info = EditorInfo()
        composeRule.runOnUiThread { composeView().onCreateInputConnection(info) }

        assertEquals(
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            info.inputType and InputType.TYPE_MASK_VARIATION,
        )
        assertEquals(0, info.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        assertEquals(EditorInfo.IME_ACTION_DONE, info.imeOptions and EditorInfo.IME_MASK_ACTION)
    }

    @Test
    fun theTermsRowIsOneSentenceWithItsLinkUnderlined() {
        setScreen()
        val sentence = composeRule.activity.getString(R.string.simperium_footer_signup, "", "", "", "")

        link().assertTextEquals(sentence)
        val layouts = mutableListOf<TextLayoutResult>()
        link().fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
            .action?.invoke(layouts)
        val text = layouts.single().layoutInput.text
        val underlined = text.spanStyles.single { it.item.textDecoration == TextDecoration.Underline }
        assertEquals("Terms and Conditions", text.substring(underlined.start, underlined.end))

        link().performClick()
        assertEquals(1, termsOpened)
    }

    @Test
    fun enterOnAHardwareKeyboardGoesOnToTheButton() {
        setScreenForAHardwareKeyboard()
        field().performTextInput("ada@example.com")

        field().performKeyInput { pressKey(Key.Enter) }

        action().assertIsFocused()
        assertEquals(emptyList<String>(), signedUp)
        action().performKeyInput { pressKey(Key.Enter) }
        assertEquals(listOf("ada@example.com"), signedUp)
    }

    @Test
    fun enterPassesOverTheButtonWhileItIsDisabled() {
        setScreenForAHardwareKeyboard()
        field().performTextInput("ada")

        field().performKeyInput { pressKey(Key.NumPadEnter) }

        link().assertIsFocused()
    }

    @Test
    fun enterInTouchModeClosesTheKeyboard() {
        setScreenWithKeyboard()
        field().performTextInput("ada@example.com")

        field().performKeyInput { pressKey(Key.Enter) }

        field().assertIsFocused()
        assertEquals(1, timesHidden)
        assertEquals(emptyList<String>(), signedUp)
    }

    @Test
    @Config(shadows = [KeyboardUp::class])
    fun withTheKeyboardUpTheFieldKeepsItsFocusThroughARebuild() {
        val tester = StateRestorationTester(composeRule)
        tester.setContent { Screen() }
        field().performClick()

        tester.emulateSavedInstanceStateRestore()

        field().assertIsFocused()
    }

    @Test
    @Config(qualifiers = "+keysexposed-qwerty")
    fun withAHardwareKeyboardTheFieldKeepsItsFocusThroughARebuild() {
        val tester = StateRestorationTester(composeRule)
        tester.setContent { Screen() }
        field().performClick()
        field().assertIsFocused()

        tester.emulateSavedInstanceStateRestore()

        field().assertIsFocused()
    }

    @Test
    fun aRebuildDoesNotBringBackAKeyboardThatWasClosed() {
        val tester = StateRestorationTester(composeRule)
        tester.setContent { Screen() }
        field().performClick()

        tester.emulateSavedInstanceStateRestore()

        field().assertIsNotFocused()
    }

    @Test
    @Config(qualifiers = "+keysexposed-qwerty")
    fun aRebuildDoesNotFocusAFieldThatHadNoFocus() {
        val tester = StateRestorationTester(composeRule)
        tester.setContent { Screen() }

        tester.emulateSavedInstanceStateRestore()

        field().assertIsNotFocused()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun theTermsRowCanBeReachedInLandscapeAtDoubleFontSize() {
        RuntimeEnvironment.setFontScale(2f)
        setScreen()

        link().performScrollTo().assertIsDisplayed()
    }

    private fun setScreen() = composeRule.setContent { Screen() }

    private fun setScreenWithKeyboard() {
        val keyboard = object : SoftwareKeyboardController {
            override fun show() = Unit

            override fun hide() {
                timesHidden++
            }
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) { Screen() }
        }
    }

    private fun assertError(message: String?) {
        field().assert(
            message?.let { SemanticsMatcher.expectValue(SemanticsProperties.Error, it) }
                ?: SemanticsMatcher.keyNotDefined(SemanticsProperties.Error),
        )
    }

    // Buttons take the focus only outside touch mode, which the first key press on a hardware keyboard leaves.
    private fun setScreenForAHardwareKeyboard() {
        lateinit var inputMode: InputModeManager
        composeRule.setContent {
            inputMode = LocalInputModeManager.current
            Screen()
        }
        composeRule.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
    }

    @Composable
    private fun Screen() {
        SimplenoteTheme {
            SignupScreen(email = email, onSignUp = { signedUp += it }, onTermsClick = { termsOpened++ })
        }
    }

    private fun field() = composeRule.onNodeWithTag(AuthTags.EMAIL)

    private fun action() = composeRule.onNodeWithTag(AuthTags.ACTION)

    private fun link() = composeRule.onNodeWithTag(AuthTags.LINK)

    private fun composeView(): View {
        val content = composeRule.activity.findViewById<ViewGroup>(android.R.id.content)
        return (content.getChildAt(0) as ViewGroup).getChildAt(0)
    }

    private fun string(id: Int) = composeRule.activity.getString(id)
}

/** Robolectric has no on-screen keyboard. This reports one in the window insets. */
@Implements(className = "android.view.ViewRootImpl", isInAndroidSdk = false)
class KeyboardUp : ShadowViewRootImpl() {
    @Implementation
    fun getWindowInsets(forceConstruct: Boolean): WindowInsets =
        WindowInsets.Builder().setVisible(WindowInsets.Type.ime(), true).build()
}
