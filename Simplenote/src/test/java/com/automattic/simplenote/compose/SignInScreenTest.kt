package com.automattic.simplenote.compose

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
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

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignInScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val email = TextFieldState()
    private val loggedIn = mutableListOf<String>()
    private val loggedInManually = mutableListOf<String>()
    private var wordPressLogins = 0

    @Test
    fun logInIsDisabledUntilTheEmailIsValid() {
        setScreen()
        node(AuthTags.ACTION).assertIsNotEnabled().assertTextEquals(string(R.string.magic_link_login))

        node(AuthTags.EMAIL).performTextInput("ada@example.com")
        node(AuthTags.ACTION).assertIsEnabled().performClick()

        assertEquals(listOf("ada@example.com"), loggedIn)
    }

    @Test
    fun spacesAroundTheAddressAreNotSent() {
        setScreen()
        node(AuthTags.EMAIL).performTextInput("  ada@example.com ")

        node(AuthTags.ACTION).assertIsEnabled().performClick()
        node(AuthTags.LINK).performClick()

        assertEquals(listOf("ada@example.com"), loggedIn)
        assertEquals(listOf("ada@example.com"), loggedInManually)
    }

    @Test
    fun doneOnAValidAddressLogsIn() {
        setScreen()
        node(AuthTags.EMAIL).performTextInput(" ada@example.com ")

        node(AuthTags.EMAIL).performImeAction()

        assertEquals(listOf("ada@example.com"), loggedIn)
    }

    @Test
    fun theFieldAsksForAnEmailAddressFromAutofill() {
        setScreen()

        node(AuthTags.EMAIL)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.EmailAddress))
    }

    @Test
    fun manualLoginTakesWhateverWasTyped() {
        setScreen()

        node(AuthTags.LINK).performClick()
        node(AuthTags.EMAIL).performTextInput("ada")
        node(AuthTags.LINK).performClick()

        assertEquals(listOf("", "ada"), loggedInManually)
    }

    @Test
    fun theManualLoginRowIsOneSentenceWithItsLinkUnderlined() {
        setScreen()

        node(AuthTags.LINK).assertTextEquals(
            composeRule.activity.getString(R.string.signin_login_with_email_manually, "", "", "", ""),
        )
        val layouts = mutableListOf<TextLayoutResult>()
        node(AuthTags.LINK).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val text = layouts.single().layoutInput.text
        val underlined = text.spanStyles.single { it.item.textDecoration == TextDecoration.Underline }
        assertEquals("log in manually", text.substring(underlined.start, underlined.end))
    }

    @Test
    fun theWordPressButtonStartsItsLogin() {
        setScreen()

        node(AuthTags.WORDPRESS)
            .assertIsEnabled()
            .assertTextEquals(string(R.string.simperium_button_login_other))
            .performClick()

        assertEquals(1, wordPressLogins)
    }

    @Test
    fun thePartsReadInTheOrderTheyShow() {
        setScreen(notice = NOTICE)

        val tops = listOf(
            node(AuthTags.NOTICE).assertTextEquals(NOTICE),
            node(AuthTags.EMAIL),
            node(AuthTags.ACTION),
            node(AuthTags.LINK),
            composeRule.onNodeWithText(string(R.string.magic_link_login_with_wordpress_or_break)),
            node(AuthTags.WORDPRESS),
        ).map { it.fetchSemanticsNode().boundsInRoot.top }

        assertEquals(tops.sorted(), tops)
    }

    @Test
    fun withoutWaitingNotesThereIsNoNotice() {
        setScreen()

        node(AuthTags.NOTICE).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun theLastButtonCanBeReachedInLandscapeAtDoubleFontSize() {
        RuntimeEnvironment.setFontScale(2f)
        setScreen(notice = NOTICE)

        node(AuthTags.WORDPRESS).performScrollTo().assertIsDisplayed()
    }

    private fun setScreen(notice: String? = null) = composeRule.setContent {
        SimplenoteTheme {
            SignInScreen(
                email = email,
                restoredNotesNotice = notice,
                onLogIn = { loggedIn += it },
                onLogInManually = { loggedInManually += it },
                onLogInWithWordPress = { wordPressLogins++ },
            )
        }
    }

    private fun node(tag: String) = composeRule.onNodeWithTag(tag)

    private fun string(id: Int) = composeRule.activity.getString(id)

    private companion object {
        const val NOTICE = "Some notes here haven't synced."
    }
}
