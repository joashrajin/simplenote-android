package com.automattic.simplenote.authentication.magiclink

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.automattic.simplenote.HiltTestActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.RobolectricTestSync
import com.automattic.simplenote.authentication.NewCredentialsActivity
import com.automattic.simplenote.compose.AuthTags
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotAccountRepository
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotMagicLinkRepository
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.ResendCooldownController
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.CompleteMagicLinkViewModel
import com.automattic.simplenote.viewmodels.MagicLinkRequestUiState
import com.automattic.simplenote.viewmodels.MagicLinkUiState
import com.automattic.simplenote.viewmodels.RequestMagicLinkViewModel
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.TimeUnit

/**
 * What the code screen does, for the person in front of it.
 *
 * The progress dialog is retained across a configuration change while the recreated confirmation fragment
 * replays the view model's Loading state, so the fragment has to adopt the retained dialog instead of
 * stacking a second one that hides the first from its terminal-state dismissal.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class MagicLinkConfirmationFragmentTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private lateinit var scenario: ActivityScenario<HiltTestActivity>

    @Before
    fun setUp() {
        // As on a phone, until a hardware key is pressed.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        ScreenshotMagicLinkRepository.completedLogins.clear()
        ScreenshotMagicLinkRepository.requestedLogins.clear()
        ScreenshotAccountRepository.tokenLogins.clear()
        LoginLinkRequests.clear(context)
        launch()
    }

    private fun launch() {
        scenario = ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false)
        scenario.onActivity {
            it.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, MagicLinkConfirmationFragment.newInstance(EMAIL), FRAGMENT_TAG)
                .commitNow()
        }
        ScreenshotHarness.settle()
    }

    @After
    fun tearDown() {
        scenario.close()
    }

    @Test
    fun theMessageNamesTheEmailInBoldOnALineOfItsOwn() {
        assertEquals("We've sent a code to \n$EMAIL. The code will be valid for a few minutes.", message())
        assertEquals(listOf(EMAIL), boldPartsOfTheMessage())
    }

    @Test
    fun logInNeedsSixCharacters() {
        assertFalse(isLogInEnabled())
        enterCode("aB12C")
        assertFalse(isLogInEnabled())
        enterCode("aB12C3")
        assertTrue(isLogInEnabled())
    }

    @Test
    fun theKeyboardSuggestsNothingAndEndsWithDone() {
        val info = codeEditorInfo()

        assertEquals(InputType.TYPE_CLASS_TEXT, info.inputType and InputType.TYPE_MASK_CLASS)
        assertEquals(0, info.inputType and InputType.TYPE_MASK_VARIATION)
        assertTrue(info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        assertEquals(EditorInfo.IME_ACTION_DONE, info.imeOptions and EditorInfo.IME_MASK_ACTION)
    }

    @Test
    fun logInSendsTheCodeForThisEmail() {
        setNetworkAvailable(true)
        enterCode("aB12C3")

        clickLogIn()
        RobolectricTestSync.settle()

        assertEquals(listOf(EMAIL to "aB12C3"), ScreenshotMagicLinkRepository.completedLogins.toList())
        assertEquals(context.getString(R.string.magic_link_general_error), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun resendRemembersTheRequestAndAsksForANewCode() {
        setNetworkAvailable(true)

        clickResend()
        RobolectricTestSync.settle()

        assertTrue(LoginLinkRequests.isRecentRequest(context, EMAIL))
        assertEquals(listOf(EMAIL), ScreenshotMagicLinkRepository.requestedLogins.toList())
        assertTrue(isResendEnabled())
    }

    @Test
    fun withoutANetworkLogInAndResendOnlySayThatOneIsNeeded() {
        setNetworkAvailable(false)
        val needsNetwork = context.getString(R.string.simperium_dialog_message_network)
        enterCode("aB12C3")

        clickLogIn()
        assertEquals(needsNetwork, ShadowToast.getTextOfLatestToast())
        ShadowToast.reset()
        clickResend()
        assertEquals(needsNetwork, ShadowToast.getTextOfLatestToast())
        RobolectricTestSync.settle()

        assertTrue(ScreenshotMagicLinkRepository.completedLogins.isEmpty())
        assertTrue(ScreenshotMagicLinkRepository.requestedLogins.isEmpty())
        assertFalse(LoginLinkRequests.isRecentRequest(context, EMAIL))
    }

    @Test
    fun aResendInProgressDisablesItsButtonAndShowsProgress() {
        setResendState(MagicLinkRequestUiState.Loading(R.string.magic_link_request_login_loading_message))

        assertFalse(isResendEnabled())
        scenario.onActivity { assertEquals(1, progressDialogs(it.supportFragmentManager).size) }
    }

    @Test
    fun recreationDuringLoadingKeepsASingleProgressDialog() {
        setState(MagicLinkUiState.Loading(R.string.magic_link_complete_login_loading_message))

        scenario.recreate()
        ScreenshotHarness.settle()

        scenario.onActivity { assertEquals(1, progressDialogs(it.supportFragmentManager).size) }
    }

    @Test
    fun errorAfterRecreationDismissesTheRetainedProgressDialog() {
        setState(MagicLinkUiState.Loading(R.string.magic_link_complete_login_loading_message))
        scenario.recreate()
        ScreenshotHarness.settle()

        setState(MagicLinkUiState.Error(messageRes = R.string.magic_link_general_error))

        scenario.onActivity { assertTrue(progressDialogs(it.supportFragmentManager).isEmpty()) }
    }

    @Test
    fun invalidCodeShowsInlineErrorAndKeepsUserOnScreen() {
        enterCode("123456")

        setState(invalidCode())

        scenario.onActivity { activity ->
            val fragment = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)
            assertNotNull(fragment)
            assertTrue(fragment!!.isAdded)
            assertFalse(activity.isFinishing)
        }
        assertEquals(context.getString(R.string.magic_link_complete_login_invalid_code_error_message), codeError())
    }

    @Test
    fun anyOtherErrorIsAToastAndNotAtTheField() {
        enterCode("123456")

        setState(
            MagicLinkUiState.Error(
                authError = MagicLinkAuthError.REQUEST_NOT_FOUND,
                messageRes = R.string.magic_link_complete_login_expired_code_error_message,
            ),
        )

        assertNull(codeError())
        assertEquals(
            context.getString(R.string.magic_link_complete_login_expired_code_error_message),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun editingCodeClearsInlineError() {
        enterCode("123456")
        setState(invalidCode())
        assertNotNull(codeError())

        enterCode("123457")

        assertNull(codeError())
    }

    @Test
    fun aNewCodeSentClearsTheInlineError() {
        enterCode("123456")
        setState(invalidCode())

        setResendState(MagicLinkRequestUiState.Success(EMAIL))

        assertNull(codeError())
    }

    @Test
    fun theInlineErrorDoesNotComeBackAfterRecreation() {
        enterCode("123456")
        setState(invalidCode())

        scenario.recreate()
        ScreenshotHarness.settle()

        assertEquals("123456", code())
        assertNull(codeError())
    }

    // The answer can land while the screen is being rebuilt, and is delivered once.
    @Test
    fun aWrongCodeAnsweredWhileTheScreenIsBeingRebuiltIsStillShown() {
        scenario.close()
        // Not through a scenario, whose recreate() first resumes the old screen, which then takes the answer.
        val controller = Robolectric.buildActivity(HiltTestActivity::class.java).setup()
        controller.get().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, MagicLinkConfirmationFragment.newInstance(EMAIL), FRAGMENT_TAG)
            .commitNow()
        enterCode("123456")

        controller.pause().stop()
        uiState(completeViewModel(controller.get())).value = invalidCode()
        // The new activity comes back as stopped as the old one was.
        controller.recreate().start().resume().visible()
        ScreenshotHarness.settle()

        assertEquals(context.getString(R.string.magic_link_complete_login_invalid_code_error_message), codeError())
    }

    @Test
    fun theCodeAndTheCursorSurviveRecreation() {
        enterCode("aB12")
        placeCursor(2)

        scenario.recreate()
        ScreenshotHarness.settle()

        assertEquals("aB12", code())
        assertEquals(2, cursor())
        assertFalse(isLogInEnabled())
    }

    @Test
    fun theCodeSurvivesTheProcess() {
        scenario.close()
        val first = Robolectric.buildActivity(HiltTestActivity::class.java).setup()
        first.get().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, MagicLinkConfirmationFragment.newInstance(EMAIL), FRAGMENT_TAG)
            .commitNow()
        enterCode("aB12C3")
        val saved = Bundle()
        first.saveInstanceState(saved).pause().stop().destroy()

        val restored = Robolectric.buildActivity(HiltTestActivity::class.java).setup(saved)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("aB12C3", code())
        assertTrue(isLogInEnabled())
    }

    @Test
    fun resendCodeSuccessStartsCooldownAndReenablesAfterTimer() {
        setResendState(MagicLinkRequestUiState.Success(EMAIL))

        assertFalse(isResendEnabled())
        assertEquals(context.getString(R.string.magic_link_resend_code_success), ShadowToast.getTextOfLatestToast())
        assertTrue(Regex("""Resend code \(\d+s\)""").matches(resendLabel()))

        finishCooldown()

        assertTrue(isResendEnabled())
        assertEquals(context.getString(R.string.magic_link_resend_code), resendLabel())
    }

    @Test
    fun theCooldownGoesOnThroughRecreation() {
        setResendState(MagicLinkRequestUiState.Success(EMAIL))

        scenario.recreate()
        ScreenshotHarness.settle()

        assertFalse(isResendEnabled())
        assertTrue(Regex("""Resend code \(\d+s\)""").matches(resendLabel()))
        finishCooldown()
        assertTrue(isResendEnabled())
    }

    @Test
    fun resendCodeErrorShowsToastAndLeavesButtonEnabled() {
        setResendState(MagicLinkRequestUiState.Error(500, R.string.magic_link_request_error_message))

        assertTrue(isResendEnabled())
        assertEquals(context.getString(R.string.magic_link_request_error_message), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun enterPasswordOpensThePasswordScreenForThisEmail() {
        var isFinishing = false
        node(AuthTags.CODE_PASSWORD).performClick()
        composeRule.waitForIdle()
        scenario.onActivity { activity ->
            val started: Intent = shadowOf(activity).nextStartedActivity
            assertEquals(NewCredentialsActivity::class.java.name, started.component?.className)
            assertTrue(started.getBooleanExtra("EXTRA_IS_LOGIN", false))
            assertEquals(EMAIL, started.getStringExtra(Intent.EXTRA_EMAIL))
            assertTrue(started.getBooleanExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD, false))
            isFinishing = activity.isFinishing
        }
        assertTrue(isFinishing)
    }

    @Test
    fun aCodeThatIsAcceptedSignsInAndFinishesTheScreen() {
        LoginLinkRequests.record(context, EMAIL)

        var isFinishing = false
        scenario.onActivity { activity ->
            uiState(completeViewModel(activity)).value = MagicLinkUiState.Success(EMAIL, "sync-token")
            isFinishing = activity.isFinishing
        }

        assertTrue(isFinishing)
        assertEquals(listOf(EMAIL to "sync-token"), ScreenshotAccountRepository.tokenLogins.toList())
        assertFalse(LoginLinkRequests.hasRecentRequest(context))
    }

    @Test
    fun aRefusedSignInShowsAnErrorAndKeepsTheScreen() {
        ScreenshotAccountRepository.canSignIn = false
        try {
            setState(MagicLinkUiState.Success(EMAIL, "sync-token"))

            scenario.onActivity { assertFalse(it.isFinishing) }
            assertEquals(context.getString(R.string.magic_link_general_error), ShadowToast.getTextOfLatestToast())
        } finally {
            ScreenshotAccountRepository.canSignIn = true
        }
    }

    @Test
    @Config(qualifiers = "+keysexposed-qwerty")
    fun enterOnAHardwareKeyboardGoesOnToTheButton() {
        // The screen reads the mode when it is drawn.
        scenario.close()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        launch()
        setNetworkAvailable(true)
        enterCode("aB12C3")

        pressEnterOnTheCode()
        RobolectricTestSync.settle()

        assertTrue(isLogInFocused())
        assertTrue(ScreenshotMagicLinkRepository.completedLogins.isEmpty())
    }

    // Below the disabled button is "Resend code", which a second Enter would press.
    @Test
    @Config(qualifiers = "+keysexposed-qwerty")
    fun enterOnAnUnfinishedCodeStaysInTheField() {
        scenario.close()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        launch()
        setNetworkAvailable(true)
        enterCode("aB12C")

        pressEnterOnTheCode()
        // Goes to whatever has the focus now.
        node(AuthTags.CODE).performKeyInput { pressKey(Key.Enter) }
        RobolectricTestSync.settle()

        assertTrue(config(AuthTags.CODE)[SemanticsProperties.Focused])
        assertTrue(ScreenshotMagicLinkRepository.requestedLogins.isEmpty())
    }

    @Test
    @Config(qualifiers = "+w640dp-h320dp-land")
    fun theLastButtonCanBeReachedOnAShortScreen() {
        val button = node(AuthTags.CODE_PASSWORD).performScrollTo().fetchSemanticsNode()

        // All of it, at its full height.
        assertEquals(button.size.height.toFloat(), button.boundsInRoot.height, 1f)
        assertTrue(button.boundsInRoot.height >= with(button.layoutInfo.density) { 48.dp.toPx() })
    }

    private fun invalidCode() = MagicLinkUiState.Error(
        authError = MagicLinkAuthError.INVALID_CODE,
        messageRes = R.string.magic_link_complete_login_invalid_code_error_message,
    )

    // The screen. Only these know how it is built.

    private fun node(tag: String) = composeRule.onNodeWithTag(tag).also { composeRule.waitForIdle() }

    private fun config(tag: String) = node(tag).fetchSemanticsNode().config

    private fun shownText(tag: String): AnnotatedString = config(tag)[SemanticsProperties.Text].single()

    private fun message(): String = shownText(AuthTags.CODE_MESSAGE).text

    private fun boldPartsOfTheMessage(): List<String> {
        val text = shownText(AuthTags.CODE_MESSAGE)
        return text.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }
            .map { text.text.substring(it.start, it.end) }
    }

    private fun code(): String = config(AuthTags.CODE)[SemanticsProperties.EditableText].text

    private fun enterCode(code: String) {
        node(AuthTags.CODE).performTextReplacement(code)
        // The screen hears of the change a moment later and clears the error of the last code. Running the looper
        // alone doesn't always get that done before a test sets the next one.
        composeRule.waitForIdle()
        ScreenshotHarness.settle()
    }

    private fun cursor(): Int = config(AuthTags.CODE)[SemanticsProperties.TextSelectionRange].start

    private fun placeCursor(position: Int) {
        node(AuthTags.CODE).performTextInputSelection(TextRange(position))
        ScreenshotHarness.settle()
    }

    private fun codeEditorInfo(): EditorInfo {
        node(AuthTags.CODE).performClick()
        ScreenshotHarness.settle()
        val info = EditorInfo()
        scenario.onActivity { composeView(it).onCreateInputConnection(info) }
        return info
    }

    private fun composeView(activity: FragmentActivity): View =
        (activity.findViewById<ViewGroup>(R.id.auth_content)).getChildAt(0)

    private fun pressEnterOnTheCode() {
        node(AuthTags.CODE).performClick().performKeyInput { pressKey(Key.Enter) }
        ScreenshotHarness.settle()
    }

    private fun codeError(): String? = config(AuthTags.CODE).getOrNull(SemanticsProperties.Error)

    private fun isLogInEnabled(): Boolean = !config(AuthTags.CODE_LOG_IN).contains(SemanticsProperties.Disabled)

    private fun isLogInFocused(): Boolean = config(AuthTags.CODE_LOG_IN)[SemanticsProperties.Focused]

    private fun clickLogIn() {
        node(AuthTags.CODE_LOG_IN).performClick()
        composeRule.waitForIdle()
    }

    private fun isResendEnabled(): Boolean = !config(AuthTags.CODE_RESEND).contains(SemanticsProperties.Disabled)

    private fun resendLabel(): String = shownText(AuthTags.CODE_RESEND).text

    private fun clickResend() {
        node(AuthTags.CODE_RESEND).performClick()
        composeRule.waitForIdle()
    }

    // The state behind the screen.

    private fun finishCooldown() {
        shadowOf(Looper.getMainLooper())
            .idleFor(ResendCooldownController.RESEND_COOLDOWN_MS, TimeUnit.MILLISECONDS)
        ScreenshotHarness.settle()
    }

    private fun setState(state: MagicLinkUiState) {
        scenario.onActivity { uiState(completeViewModel(it)).value = state }
        ScreenshotHarness.settle()
    }

    private fun setResendState(state: MagicLinkRequestUiState) {
        scenario.onActivity { activity ->
            val fragment = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!
            val viewModel = ViewModelProvider(fragment)[RequestMagicLinkViewModel::class.java]
            resendUiState(viewModel).value = state
        }
        ScreenshotHarness.settle()
    }

    private fun completeViewModel(activity: FragmentActivity): CompleteMagicLinkViewModel {
        val fragment = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!
        return ViewModelProvider(fragment)[CompleteMagicLinkViewModel::class.java]
    }

    @Suppress("UNCHECKED_CAST")
    private fun uiState(viewModel: CompleteMagicLinkViewModel): MutableLiveData<MagicLinkUiState> =
        CompleteMagicLinkViewModel::class.java.getDeclaredField("_magicLinkUiState")
            .apply { isAccessible = true }
            .get(viewModel) as MutableLiveData<MagicLinkUiState>

    @Suppress("UNCHECKED_CAST")
    private fun resendUiState(viewModel: RequestMagicLinkViewModel): MutableLiveData<MagicLinkRequestUiState> =
        RequestMagicLinkViewModel::class.java.getDeclaredField("_magicLinkRequestUiState")
            .apply { isAccessible = true }
            .get(viewModel) as MutableLiveData<MagicLinkRequestUiState>

    private fun setNetworkAvailable(available: Boolean) {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = if (available) {
            ShadowNetworkCapabilities.newInstance()
                .also { shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        } else {
            null
        }
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, capabilities)
    }

    private fun progressDialogs(fragmentManager: FragmentManager) =
        fragmentManager.fragments.filterIsInstance<SimplenoteProgressDialogFragment>()

    private companion object {
        const val EMAIL = "user@example.com"
        const val FRAGMENT_TAG = "magic_link_confirmation"
    }
}
