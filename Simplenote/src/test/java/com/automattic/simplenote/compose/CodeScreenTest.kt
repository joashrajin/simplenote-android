package com.automattic.simplenote.compose

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.autofill.FillableData
import androidx.compose.ui.autofill.createFromText
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The code field and what is around it. A code copied out of an email often brings a space or a line break along. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h740dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CodeScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val code = TextFieldState()
    private var error by mutableStateOf<String?>(null)
    private var codeChanges = 0

    @Test
    fun theFieldTakesOnlySixAsciiLettersAndDigits() {
        setScreen()

        type("aB-é12")
        assertCode("aB12")

        clear()
        type("aB12C3D4")
        assertCode("aB12C3")
    }

    @Test
    @Config(sdk = [23, 35])
    fun aCodePastedWithSpacesOrLineBreaksAroundItKeepsAllSixCharacters() {
        setScreen()

        for (pasted in listOf(" ABC123", "ABC123 ", "\nABC123\n", "\r\n  ABC123  ", "\u00a0ABC123\u00a0")) {
            clear()
            paste(pasted)
            assertCode("ABC123")
        }
    }

    // Nothing but the surrounding space is new: a sentence around a code must not fill the field with a wrong one.
    @Test
    fun otherTextIsStillCutToSixBeforeItIsFiltered() {
        setScreen()

        paste("Code: ABC123")
        assertCode("Code")

        clear()
        paste("aB12C3D4")
        assertCode("aB12C3")
    }

    @Test
    fun whatIsAddedToAPartlyTypedCodeFillsOnlyTheRoomThatIsLeft() {
        setScreen()
        type("ABC")

        paste("DEF123")

        assertCode("ABCDEF")
    }

    @Test
    fun twoInsertionsMadeAtOnceStillEndAtSix() {
        setScreen()
        type("ABC12")

        composeRule.runOnUiThread {
            val connection = inputConnection()
            connection.beginBatchEdit()
            connection.commitText("d", 1)
            connection.setSelection(0, 0)
            connection.commitText("e", 1)
            connection.endBatchEdit()
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle { assertEquals(6, code.text.length) }
    }

    @Test
    fun aCodeFilledByAutofillGoesThroughTheSameRules() {
        setScreen()

        composeRule.onNodeWithTag(AuthTags.CODE)
            .performSemanticsAction(SemanticsActions.OnFillData) { it(FillableData.createFromText(" aB-12C3 ")!!) }

        assertCode("aB12C")
    }

    @Test
    fun autofillAndAccessibilityAreToldItIsAOneTimeCodeOfSix() {
        setScreen()

        composeRule.onNodeWithTag(AuthTags.CODE)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.SmsOtpCode))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.MaxTextLength, 6))
    }

    @Test
    fun anErrorIsAtTheFieldAndReadOut() {
        setScreen()
        composeRule.onNodeWithTag(AuthTags.CODE).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        // A screen reader is told of a change only in a line it already had, and it has none that is 0 wide.
        val line = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        val before = composeRule.onNode(line, useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(before.size.width > 0)

        error = "Wrong code"

        composeRule.onNodeWithTag(AuthTags.CODE)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Wrong code"))
        composeRule.onNodeWithText("Wrong code", useUnmergedTree = true).assert(line)
        assertEquals(before.id, composeRule.onNode(line, useUnmergedTree = true).fetchSemanticsNode().id)
    }

    @Test
    fun onlyAChangeOfTheTextIsAChangeOfTheCode() {
        setScreen()
        composeRule.waitForIdle()
        assertEquals(0, codeChanges)

        type("AB")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AuthTags.CODE).performTextInputSelection(TextRange(1))
        type("-")
        composeRule.waitForIdle()

        assertCode("AB")
        assertEquals(1, codeChanges)
    }

    private fun setScreen() = composeRule.setContent {
        SimplenoteTheme {
            CodeScreen(
                email = "ada@example.com",
                code = code,
                error = error,
                isResendEnabled = true,
                resendSecondsLeft = null,
                onCodeChanged = { codeChanges++ },
                onLogIn = {},
                onResend = {},
                onLogInWithPassword = {},
            )
        }
    }

    // As a keyboard does it.
    private fun type(text: String) {
        composeRule.onNodeWithTag(AuthTags.CODE).performClick()
        composeRule.waitForIdle()
        composeRule.runOnUiThread { inputConnection().commitText(text, 1) }
        composeRule.waitForIdle()
    }

    private fun paste(text: String) {
        val clipboard = composeRule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("code", text))
        composeRule.onNodeWithTag(AuthTags.CODE).performClick().performSemanticsAction(SemanticsActions.PasteText)
        composeRule.waitForIdle()
    }

    private fun clear() {
        composeRule.runOnUiThread { code.clearText() }
        composeRule.waitForIdle()
    }

    private fun assertCode(expected: String) {
        composeRule.runOnIdle { assertEquals(expected, code.text.toString()) }
    }

    private fun inputConnection(): InputConnection =
        checkNotNull(composeView().onCreateInputConnection(EditorInfo()))

    private fun composeView(): View {
        val content = composeRule.activity.findViewById<ViewGroup>(android.R.id.content)
        return (content.getChildAt(0) as ViewGroup).getChildAt(0)
    }
}
