package com.automattic.simplenote.authentication.magiclink

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import android.text.InputType
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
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
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotAccountRepository
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotMagicLinkRepository
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.CompleteMagicLinkViewModel
import com.automattic.simplenote.viewmodels.MagicLinkRequestUiState
import com.automattic.simplenote.viewmodels.MagicLinkUiState
import com.automattic.simplenote.viewmodels.RequestMagicLinkViewModel
import com.google.android.material.textfield.TextInputLayout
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
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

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
    fun theKeyboardSuggestsNothingAndHasAReturnKey() {
        val info = codeEditorInfo()

        assertEquals(InputType.TYPE_CLASS_TEXT, info.inputType and InputType.TYPE_MASK_CLASS)
        assertEquals(0, info.inputType and InputType.TYPE_MASK_VARIATION)
        assertTrue(info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        // The field is multi-line, though nothing it accepts starts a new line.
        assertTrue(info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0)
        assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0)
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
        first.get().findViewById<EditText>(R.id.confirmation_code_textfield).setText("aB12C3")
        val saved = Bundle()
        first.saveInstanceState(saved).pause().stop().destroy()

        val restored = Robolectric.buildActivity(HiltTestActivity::class.java).setup(saved)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            "aB12C3",
            restored.get().findViewById<EditText>(R.id.confirmation_code_textfield).text.toString(),
        )
        assertTrue(restored.get().findViewById<Button>(R.id.confirmation_code_button).isEnabled)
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
        scenario.onActivity { activity ->
            activity.findViewById<View>(R.id.login_with_password_button).performClick()

            val started: Intent = shadowOf(activity).nextStartedActivity
            assertEquals(NewCredentialsActivity::class.java.name, started.component?.className)
            assertTrue(started.getBooleanExtra("EXTRA_IS_LOGIN", false))
            assertEquals(EMAIL, started.getStringExtra(Intent.EXTRA_EMAIL))
            assertTrue(started.getBooleanExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD, false))
            assertTrue(activity.isFinishing)
        }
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
    fun enterOnAHardwareKeyboardDoesNothing() {
        // A window opened after a key was pressed is out of touch mode.
        scenario.close()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        launch()
        setNetworkAvailable(true)
        enterCode("aB12C3")

        pressEnterOnTheCode()
        RobolectricTestSync.settle()

        assertEquals("aB12C3", code())
        assertFalse(isLogInFocused())
        assertTrue(ScreenshotMagicLinkRepository.completedLogins.isEmpty())
    }

    @Test
    @Config(qualifiers = "+w640dp-h320dp-land")
    fun theLastButtonCanBeReachedOnAShortScreen() {
        scenario.onActivity { activity ->
            val view = activity.supportFragmentManager.findFragmentByTag(FRAGMENT_TAG)!!.requireView()
            val button = view.findViewById<View>(R.id.login_with_password_button)
            button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)

            val visible = Rect()
            assertTrue(button.getGlobalVisibleRect(visible))
            assertEquals(button.height, visible.height())
        }
    }

    private fun invalidCode() = MagicLinkUiState.Error(
        authError = MagicLinkAuthError.INVALID_CODE,
        messageRes = R.string.magic_link_complete_login_invalid_code_error_message,
    )

    // The screen. Only these know how it is built.

    private fun <T> onView(id: Int, block: (View) -> T): T {
        var result: T? = null
        scenario.onActivity { result = block(it.findViewById(id)) }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun message(): String = onView(R.id.magic_link_enter_code_message) { (it as TextView).text.toString() }

    private fun boldPartsOfTheMessage(): List<String> = onView(R.id.magic_link_enter_code_message) { view ->
        val text = (view as TextView).text as Spanned
        text.getSpans(0, text.length, StyleSpan::class.java)
            .filter { it.style == Typeface.BOLD }
            .map { text.substring(text.getSpanStart(it), text.getSpanEnd(it)) }
    }

    private fun code(): String = onView(R.id.confirmation_code_textfield) { (it as EditText).text.toString() }

    private fun enterCode(code: String) = onView(R.id.confirmation_code_textfield) { (it as EditText).setText(code) }
        .also { ScreenshotHarness.settle() }

    private fun cursor(): Int = onView(R.id.confirmation_code_textfield) { (it as EditText).selectionStart }

    private fun placeCursor(position: Int) =
        onView(R.id.confirmation_code_textfield) { (it as EditText).setSelection(position) }

    private fun codeEditorInfo(): EditorInfo = onView(R.id.confirmation_code_textfield) {
        it.requestFocus()
        EditorInfo().also(it::onCreateInputConnection)
    }

    private fun pressEnterOnTheCode() = onView(R.id.confirmation_code_textfield) {
        it.requestFocus()
        it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
    }

    private fun codeError(): String? = onView(R.id.confirmation_code_input_layout) {
        (it as TextInputLayout).error?.toString()
    }

    private fun isLogInEnabled(): Boolean = onView(R.id.confirmation_code_button) { it.isEnabled }

    private fun isLogInFocused(): Boolean = onView(R.id.confirmation_code_button) { it.isFocused }

    private fun clickLogIn() = onView(R.id.confirmation_code_button) { it.performClick() }

    private fun isResendEnabled(): Boolean = onView(R.id.resend_code_button) { it.isEnabled }

    private fun resendLabel(): String = onView(R.id.resend_code_button) { (it as Button).text.toString() }

    private fun clickResend() = onView(R.id.resend_code_button) { it.performClick() }

    // The state behind the screen.

    private fun finishCooldown() {
        shadowOf(Looper.getMainLooper())
            .idleFor(MagicLinkConfirmationFragment.RESEND_COOLDOWN_MS, TimeUnit.MILLISECONDS)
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
