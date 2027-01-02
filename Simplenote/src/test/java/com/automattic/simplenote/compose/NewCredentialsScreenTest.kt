package com.automattic.simplenote.compose

import android.app.Application
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.autofill.FillableData
import androidx.compose.ui.autofill.createFromText
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewCredentialsScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val form = CredentialsForm()
    private var submitted = 0
    private var footerClicks = 0
    private var wentBack = 0
    private var timesHidden = 0

    @Test
    fun logInIsDisabledUntilTheAddressIsValidAndThePasswordHasFourCharacters() {
        setScreen()
        action().assertTextEquals(string(R.string.simperium_button_login)).assertIsNotEnabled()

        email().performTextInput(" ada@example.com ")
        password().performTextInput("123")
        action().assertIsNotEnabled()

        password().performTextInput("4")
        action().assertIsEnabled().performClick()
        assertEquals(1, submitted)
    }

    @Test
    fun signUpNeedsEightPasswordCharactersAndLinksTheTerms() {
        setScreen(isLogin = false)
        action().assertTextEquals(string(R.string.simperium_button_signup))
        link().assertTextEquals(composeRule.activity.getString(R.string.simperium_footer_signup, "", "", "", ""))

        email().performTextInput("ada@example.com")
        password().performTextInput("1234567")
        action().assertIsNotEnabled()

        password().performTextInput("8")
        action().assertIsEnabled()
    }

    @Test
    fun theLinkAndTheBackArrowDoWhatTheySay() {
        setScreen()
        link().assertTextEquals("Forgot password?").performClick()
        composeRule.onNodeWithContentDescription(
            string(androidx.appcompat.R.string.abc_action_bar_up_description),
        ).performClick()

        assertEquals(1, footerClicks)
        assertEquals(1, wentBack)
    }

    @Test
    fun nothingIsMarkedWhenTheScreenOpens() {
        setScreen()

        assertError(email(), null)
        assertError(password(), null)
    }

    @Test
    fun leavingTheEmailFieldWithNoValidAddressMarksItUntilItIsEnteredAgain() {
        setScreen()
        email().performClick()
        password().performClick()
        assertError(email(), R.string.simperium_error_email)

        email().performClick()

        assertError(email(), null)
    }

    @Test
    fun leavingAValidAddressThatHasSpacesAroundItMarksNothing() {
        setScreen()
        email().performTextInput(" ada@example.com ")

        password().performClick()

        assertError(email(), null)
    }

    @Test
    fun leavingAShortPasswordMarksItUntilItIsEnteredAgain() {
        setScreen()
        password().performTextInput("123")
        email().performClick()
        assertError(password(), R.string.simperium_error_password)

        password().performClick()

        assertError(password(), null)
    }

    // Autofill and password managers write into a field without giving it the focus.
    @Test
    fun aMarkGoesWhenTheFieldIsFilledFromOutside() {
        setScreen()
        email().performClick()
        password().performTextInput("1")
        assertError(email(), R.string.simperium_error_email)

        fill(email(), "ada@")

        password().assertIsFocused()
        assertError(email(), null)

        email().performClick()
        assertError(password(), R.string.simperium_error_password)

        fill(password(), "12")

        email().assertIsFocused()
        assertError(password(), null)
    }

    @Test
    fun typingAfterARefusedDoneTakesTheMarkAway() {
        setScreen()
        email().performTextInput("ada@example.com")
        password().performTextInput("1")
        password().performImeAction()
        assertError(password(), R.string.simperium_error_password)

        password().performTextInput("2")

        assertError(password(), null)
    }

    @Test
    fun aMarkShowsOnlyWhileSomethingIsWrong() {
        setScreen()
        email().performClick()
        password().performClick()
        assertError(email(), R.string.simperium_error_email)

        composeRule.runOnIdle { form.email.setTextAndPlaceCursorAtEnd("ada@example.com") }

        assertError(email(), null)
    }

    @Test
    fun nextOnTheEmailGoesToThePassword() {
        setScreen()
        email().performTextInput("ada@example.com")

        email().performImeAction()

        password().assertIsFocused()
        assertError(password(), null)
    }

    @Test
    fun enterOnTheEmailStopsAtThePassword() {
        setScreenForAHardwareKeyboard()
        email().performTextInput("ada@example.com")

        email().performKeyInput { pressKey(Key.Enter) }

        password().assertIsFocused()
        assertError(password(), null)
    }

    @Test
    fun doneOnACompleteFormClosesTheKeyboardAndSendsIt() {
        setScreenWithKeyboard()
        email().performTextInput("ada@example.com")
        password().performTextInput("hunter22")

        password().performImeAction()

        assertEquals(1, submitted)
        assertEquals(1, timesHidden)
    }

    @Test
    fun doneOnAnUnfinishedFormMarksWhatIsWrongAndKeepsTheKeyboard() {
        setScreenWithKeyboard()
        email().performTextInput("ada@example")
        password().performTextInput("1")

        password().performImeAction()

        assertError(email(), R.string.simperium_error_email)
        assertError(password(), R.string.simperium_error_password)
        assertEquals(0, submitted)
        assertEquals(0, timesHidden)
    }

    @Test
    fun doneWithNoAddressSaysSo() {
        setScreen()
        password().performTextInput("hunter22")

        password().performImeAction()

        assertError(email(), R.string.simperium_error_email)
        assertError(password(), null)
        assertEquals(0, submitted)
    }

    @Test
    fun enterOnThePasswordGoesOnToTheButton() {
        setScreenForAHardwareKeyboard()
        email().performTextInput("ada@example.com")
        password().performTextInput("hunter22")

        password().performKeyInput { pressKey(Key.Enter) }

        action().assertIsFocused()
        assertEquals(0, submitted)
        action().performKeyInput { pressKey(Key.Enter) }
        assertEquals(1, submitted)
    }

    @Test
    fun enterOnAnUnfinishedFormMarksItAndDoesNotGoOnToTheLink() {
        setScreenForAHardwareKeyboard()
        email().performTextInput("ada@example.com")
        password().performTextInput("1")

        password().performKeyInput { pressKey(Key.NumPadEnter) }

        assertError(password(), R.string.simperium_error_password)
        link().assertIsNotFocused()
        assertEquals(0, footerClicks)
    }

    @Test
    fun enterOnTheShowPasswordButtonShowsThePassword() {
        setScreenForAHardwareKeyboard()
        email().performTextInput("ada@example.com")
        password().performTextInput("1")
        password().performKeyInput { pressKey(Key.Tab) }
        toggle().assertIsFocused()

        toggle().performKeyInput { pressKey(Key.Enter) }

        toggle().assertIsOn().assertIsFocused()
        assertError(password(), null)
    }

    @Test
    fun thePasswordIsHiddenUntilItIsAskedFor() {
        setScreen()
        composeRule.runOnIdle { form.password.setTextAndPlaceCursorAtEnd("hunter22") }
        assertEquals("\u2022".repeat(8), drawnText(password()))
        toggle().assertIsOff().assertContentDescriptionEqualsOnChild(
            string(com.google.android.material.R.string.password_toggle_content_description),
        )

        toggle().performClick()

        toggle().assertIsOn()
        assertEquals("hunter22", drawnText(password()))
        toggle().performClick()
        assertEquals("\u2022".repeat(8), drawnText(password()))
    }

    @Test
    fun accessibilityServicesGetDotsWhileThePasswordIsHidden() {
        setScreen()
        password().performTextInput("hunter22")
        val accessibilityText = { password().fetchSemanticsNode().config[SemanticsProperties.EditableText].text }

        assertEquals("\u2022".repeat(8), accessibilityText())
        // What a password manager saves is still the password.
        password().assert(SemanticsMatcher("has the password to save") {
            it.config[SemanticsProperties.FillableData].textValue?.toString() == "hunter22"
        })

        toggle().performClick()

        assertEquals("hunter22", accessibilityText())
    }

    @Test
    fun theFieldsAskAutofillForAnAddressAndAPassword() {
        setScreen()

        email().assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.EmailAddress))
        password()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Password))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
    }

    @Test
    fun signingUpAsksAutofillForANewPassword() {
        setScreen(isLogin = false)

        password().assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.NewPassword))
    }

    @Test
    fun theKeyboardsSuitAnAddressAndAPassword() {
        setScreen()
        email().performClick()
        val forEmail = inputInfo()
        password().performClick()
        val forPassword = inputInfo()

        assertEquals(
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            forEmail.inputType and InputType.TYPE_MASK_VARIATION,
        )
        assertEquals(EditorInfo.IME_ACTION_NEXT, forEmail.imeOptions and EditorInfo.IME_MASK_ACTION)
        assertEquals(InputType.TYPE_TEXT_VARIATION_PASSWORD, forPassword.inputType and InputType.TYPE_MASK_VARIATION)
        assertEquals(0, forPassword.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        assertEquals(EditorInfo.IME_ACTION_DONE, forPassword.imeOptions and EditorInfo.IME_MASK_ACTION)
    }

    @Test
    fun aKnownAccountIsNamedInPlaceOfTheEmailField() {
        setScreen(accountEmail = "ada@example.com")

        composeRule.onNodeWithTag(AuthTags.ACCOUNT_MESSAGE)
            .assertTextEquals("Enter the password for the account ada@example.com")
        val text = layout(composeRule.onNodeWithTag(AuthTags.ACCOUNT_MESSAGE)).layoutInput.text
        val bold = text.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
        assertEquals("ada@example.com", text.substring(bold.start, bold.end))
        email().assertDoesNotExist()
        // A password manager reads the address from here, and can't write over it.
        composeRule.onNodeWithTag(AuthTags.ACCOUNT_MESSAGE)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.EmailAddress))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnFillData))
            .assert(SemanticsMatcher("can be saved as the address") {
                it.config[SemanticsProperties.FillableData].textValue?.toString() == "ada@example.com"
            })
        change().assertTextEquals(string(R.string.fullscreen_review_account_button_secondary))
        password().performTextInput("hunter22")
        action().assertIsEnabled()
    }

    @Test
    fun changingTheAccountShowsItsFieldReadyToTypeIn() {
        setScreen(accountEmail = "ada@example.com")
        password().performClick()

        change().performClick()

        email().assertIsFocused()
        assertEquals("ada@example.com", form.email.text.toString())
        change().assertDoesNotExist()
        composeRule.onNodeWithTag(AuthTags.ACCOUNT_MESSAGE).assertDoesNotExist()
        // The password was only left because of the button.
        assertError(password(), null)
        assertError(email(), null)
    }

    @Test
    fun changingTheAccountLeavesAShortPasswordMarked() {
        setScreen(accountEmail = "ada@example.com")
        password().performTextInput("12")

        change().performClick()

        assertError(password(), R.string.simperium_error_password)
    }

    @Test
    @Config(sdk = [23])
    fun theFieldsAreMarkedTheSameWayOnTheOldestAndroid() {
        setScreen()
        assertError(email(), null)
        email().performClick()
        password().performClick()

        assertError(email(), R.string.simperium_error_email)
        assertError(password(), null)
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun theLinkCanBeReachedInLandscapeAtDoubleFontSize() {
        RuntimeEnvironment.setFontScale(2f)
        setScreen()

        link().performScrollTo().assertIsDisplayed()
    }

    private fun setScreen(isLogin: Boolean = true, accountEmail: String? = null) {
        prepare(accountEmail)
        composeRule.setContent { Screen(isLogin, accountEmail) }
    }

    private fun setScreenWithKeyboard() {
        val keyboard = object : SoftwareKeyboardController {
            override fun show() = Unit

            override fun hide() {
                timesHidden++
            }
        }
        prepare(accountEmail = null)
        composeRule.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                Screen(isLogin = true, accountEmail = null)
            }
        }
    }

    // Buttons take the focus only outside touch mode, which the first key press on a hardware keyboard leaves.
    private fun setScreenForAHardwareKeyboard() {
        lateinit var inputMode: InputModeManager
        prepare(accountEmail = null)
        composeRule.setContent {
            inputMode = LocalInputModeManager.current
            Screen(isLogin = true, accountEmail = null)
        }
        composeRule.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
    }

    // What the activity does before it shows the screen.
    private fun prepare(accountEmail: String?) {
        composeRule.activity.setTheme(R.style.Style_Default)
        accountEmail?.let { form.email.setTextAndPlaceCursorAtEnd(it) }
    }

    @Composable
    private fun Screen(isLogin: Boolean, accountEmail: String?) {
        SimplenoteTheme {
            NewCredentialsScreen(
                form = form,
                isLogin = isLogin,
                minimumPasswordLength = if (isLogin) 4 else 8,
                accountEmail = accountEmail,
                onNavigateBack = { wentBack++ },
                onSubmit = { submitted++ },
                onFooterClick = { footerClicks++ },
            )
        }
    }

    private fun assertError(node: SemanticsNodeInteraction, message: Int?) {
        node.assert(
            message?.let { SemanticsMatcher.expectValue(SemanticsProperties.Error, string(it)) }
                ?: SemanticsMatcher.keyNotDefined(SemanticsProperties.Error),
        )
    }

    private fun SemanticsNodeInteraction.assertContentDescriptionEqualsOnChild(
        description: String,
    ) {
        onChildren()[0].assertContentDescriptionEquals(description)
    }

    private fun fill(node: SemanticsNodeInteraction, text: String) {
        node.performSemanticsAction(SemanticsActions.OnFillData) { it(FillableData.createFromText(text)!!) }
        composeRule.waitForIdle()
    }

    private fun layout(node: SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    /** The characters on screen, which for a hidden password are not its own. */
    private fun drawnText(node: SemanticsNodeInteraction): String {
        composeRule.waitForIdle()
        return layout(node).layoutInput.text.text
    }

    private fun inputInfo(): EditorInfo {
        val info = EditorInfo()
        composeRule.runOnUiThread { composeView().onCreateInputConnection(info) }
        return info
    }

    private fun composeView(): View {
        val content = composeRule.activity.findViewById<ViewGroup>(android.R.id.content)
        return (content.getChildAt(0) as ViewGroup).getChildAt(0)
    }

    private fun email() = composeRule.onNodeWithTag(AuthTags.EMAIL)

    private fun password() = composeRule.onNodeWithTag(AuthTags.PASSWORD)

    private fun toggle() = composeRule.onNodeWithTag(AuthTags.PASSWORD_TOGGLE, useUnmergedTree = true)

    private fun action() = composeRule.onNodeWithTag(AuthTags.ACTION)

    private fun link() = composeRule.onNodeWithTag(AuthTags.LINK)

    private fun change() = composeRule.onNodeWithTag(AuthTags.ACCOUNT_CHANGE)

    private fun string(id: Int) = composeRule.activity.getString(id)
}
