package com.automattic.simplenote.authentication

import android.app.Application
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.BuildConfig
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.AccountVerificationEmailHandler
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.google.android.material.textfield.TextInputLayout
import com.simperium.Simperium
import com.simperium.SimperiumNotInitializedException
import com.simperium.client.AuthException
import com.simperium.client.AuthException.FailureType
import com.simperium.client.AuthProvider
import com.simperium.client.AuthResponseListener
import com.simperium.client.User
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast
import java.time.Duration

/**
 * Characterizes NewCredentialsActivity: the intent-driven setup (login vs signup, prefilled email and
 * password, hidden email field), the button enablement rules, the focus validation errors, the
 * login/signup submit paths against a mocked Simperium, the Simperium auth listener failure mapping,
 * the success handler, and every error dialog it can show.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NewCredentialsActivityCharacterizationTest {
    class TestActivity : NewCredentialsActivity() {
        val loginMode: Boolean get() = isLogin

        fun emailText(): String = getEmail()

        fun success(user: User, userId: String?, token: String?, provider: AuthProvider) =
            handleResponseSuccess(user, userId, token, provider)

        fun error(message: String?) = showDialogError(message)

        fun existingAccount() = showDialogErrorExistingAccount()

        fun compromised() = showCompromisedPasswordDialog()

        fun hideProgress() = hideDialogProgress()

        fun save(outState: Bundle) = onSaveInstanceState(outState)
    }

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val simperium = mock<Simperium>()
    private lateinit var simperiumStatic: MockedStatic<Simperium>
    private lateinit var accountStreams: MockedStatic<AccountStreams>
    private val controllers = mutableListOf<ActivityController<TestActivity>>()

    @Before
    fun setUp() {
        shadowOf(application).checkActivities(true)
        AppLog.clearForTesting()
        simperiumStatic = mockStatic(Simperium::class.java)
        simperiumStatic.`when`<Simperium> { Simperium.getInstance() }.thenReturn(simperium)
        // A sign-in finds nothing left of an earlier logout.
        accountStreams = mockStatic(AccountStreams::class.java)
        accountStreams.`when`<Boolean> { AccountStreams.prepareSignIn(anyOrNull(), anyOrNull()) }.thenReturn(true)
    }

    @After
    fun tearDown() {
        controllers.forEach { it.destroy() }
        simperiumStatic.close()
        accountStreams.close()
    }

    // region setup

    @Test
    fun signupModeIsTheDefaultAndTitlesTheToolbarAndButtonForSignup() {
        val activity = launch()

        assertFalse(activity.loginMode)
        assertEquals(activity.getString(R.string.simperium_button_signup), toolbarTitle(activity))
        assertEquals(activity.getString(R.string.simperium_button_signup), button(activity).text.toString())
        val displayOptions = activity.supportActionBar!!.displayOptions
        assertTrue(displayOptions and androidx.appcompat.app.ActionBar.DISPLAY_HOME_AS_UP != 0)
        assertEquals("", emailLayout(activity).editText!!.text.toString())
        assertEquals("", passwordLayout(activity).editText!!.text.toString())
    }

    @Test
    fun loginExtraSwitchesTitleButtonAndFooterToLogin() {
        val activity = launch(isLogin = true, email = "a@b.com")

        assertTrue(activity.loginMode)
        assertEquals(activity.getString(R.string.simperium_button_login), toolbarTitle(activity))
        assertEquals(activity.getString(R.string.simperium_button_login), button(activity).text.toString())
        assertEquals("Forgot password?", footer(activity).text.toString())
    }

    @Test
    fun signupFooterShowsTermsLink() {
        val activity = launch()

        assertEquals("By creating an account, you agree to our Terms and Conditions", footer(activity).text.toString())
    }

    @Test
    fun debugLoginPrefillsEmailAndPasswordFromBuildConfigWhenNoExtrasGiven() {
        // BuildConfig.LOGIN_* are blank without decrypted secrets, which would make this assertion vacuous.
        assumeTrue(BuildConfig.DEBUG && BuildConfig.LOGIN_EMAIL.isNotEmpty())
        val activity = launch(isLogin = true)

        assertEquals(BuildConfig.LOGIN_EMAIL, emailLayout(activity).editText!!.text.toString())
        assertEquals(BuildConfig.LOGIN_PASSWORD, passwordLayout(activity).editText!!.text.toString())
    }

    @Test
    fun emailAndPasswordExtrasPrefillTheFields() {
        val activity = launch(isLogin = true, email = "me@example.com", password = "hunter22")

        assertEquals("me@example.com", emailLayout(activity).editText!!.text.toString())
        assertEquals("hunter22", passwordLayout(activity).editText!!.text.toString())
        assertEquals("me@example.com", activity.emailText())
    }

    @Test
    fun simperiumNotInitializedIsSwallowedAndSubmitIsANoOp() {
        simperiumStatic.`when`<Simperium> { Simperium.getInstance() }
            .thenThrow(SimperiumNotInitializedException("not ready"))
        setNetworkAvailable(true)
        val activity = launch(isLogin = true, email = "me@example.com", password = "hunter22")

        button(activity).performClick()

        verify(simperium, never()).authorizeUser(any(), any(), any())
        assertNotNull(progressDialog(activity))
    }

    @Test
    fun hideEmailFieldWithValidEmailShowsPasswordPromptInsteadOfEmailInput() {
        val activity = launch(isLogin = true, email = "me@example.com", hideEmail = true)

        val message = activity.findViewById<TextView>(R.id.login_with_password_email_message)
        val changeButton = activity.findViewById<Button>(R.id.login_with_password_change_email)
        assertEquals(View.VISIBLE, message.visibility)
        assertEquals(View.VISIBLE, changeButton.visibility)
        assertEquals(View.GONE, emailLayout(activity).visibility)
        assertEquals("Enter the password for the account me@example.com", message.text.toString())
    }

    @Test
    fun hideEmailFieldWithWhitespacePaddedEmailShowsTrimmedPromptAndChangeButtonRevealsEditableEmail() {
        val activity = launch(isLogin = true, email = "  me@example.com  ", hideEmail = true)

        val message = activity.findViewById<TextView>(R.id.login_with_password_email_message)
        val changeButton = activity.findViewById<Button>(R.id.login_with_password_change_email)
        assertEquals(View.VISIBLE, message.visibility)
        assertEquals(View.VISIBLE, changeButton.visibility)
        assertEquals(View.GONE, emailLayout(activity).visibility)
        assertEquals("Enter the password for the account me@example.com", message.text.toString())

        changeButton.performClick()

        assertEquals(View.GONE, message.visibility)
        assertEquals(View.GONE, changeButton.visibility)
        assertEquals(View.VISIBLE, emailLayout(activity).visibility)
        assertEquals("me@example.com", emailLayout(activity).editText!!.text.toString())
        assertTrue(emailLayout(activity).editText!!.isFocused)
    }

    @Test
    fun hideEmailFieldWithInvalidEmailKeepsEmailInput() {
        val activity = launch(isLogin = true, email = "not-an-email", hideEmail = true)

        val message = activity.findViewById<TextView>(R.id.login_with_password_email_message)
        val changeButton = activity.findViewById<Button>(R.id.login_with_password_change_email)
        assertEquals(View.GONE, message.visibility)
        assertEquals(View.GONE, changeButton.visibility)
        assertEquals(View.VISIBLE, emailLayout(activity).visibility)
    }

    @Test
    fun validEmailWithoutHideFlagKeepsEmailInputAndHidesPasswordPrompt() {
        val activity = launch(isLogin = true, email = "me@example.com")

        val message = activity.findViewById<TextView>(R.id.login_with_password_email_message)
        assertEquals(View.GONE, message.visibility)
        assertEquals(View.VISIBLE, emailLayout(activity).visibility)
    }

    @Test
    fun savedStateRestoresEmailAndPassword() {
        val saved = Bundle().apply {
            putString("STATE_EMAIL", "saved@example.com")
            putString("STATE_PASSWORD", "savedpass")
        }
        val controller = Robolectric.buildActivity(TestActivity::class.java, intent())
        controllers += controller
        controller.create(saved)
        val activity = controller.get()

        assertEquals("saved@example.com", emailLayout(activity).editText!!.text.toString())
        assertEquals("savedpass", passwordLayout(activity).editText!!.text.toString())
    }

    @Test
    fun onSaveInstanceStateWritesCurrentEmailAndPassword() {
        val activity = launch(email = "me@example.com", password = "hunter22")
        emailLayout(activity).editText!!.setText("changed@example.com")
        val outState = Bundle()

        activity.save(outState)

        assertEquals("changed@example.com", outState.getString("STATE_EMAIL"))
        assertEquals("hunter22", outState.getString("STATE_PASSWORD"))
    }

    @Test
    fun automateLoginExtraStartsLoginWithPrefilledCredentials() {
        setNetworkAvailable(true)
        val activity = launch(isLogin = true, email = "me@example.com", password = "hunter22", automate = true)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        verify(simperium, never()).authorizeUser(any(), any(), any())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))

        verify(simperium).authorizeUser(eq("me@example.com"), eq("hunter22"), any())
        assertNotNull(progressDialog(activity))
    }

    // endregion

    // region button state and validation

    @Test
    fun buttonIsDisabledUntilEmailIsValidAndPasswordMeetsSignupMinimum() {
        val activity = launch(email = "me@example.com")

        assertFalse(button(activity).isEnabled)
        passwordLayout(activity).editText!!.setText("1234567")
        assertFalse(button(activity).isEnabled)
        passwordLayout(activity).editText!!.setText("12345678")
        assertTrue(button(activity).isEnabled)
        emailLayout(activity).editText!!.setText("nope")
        assertFalse(button(activity).isEnabled)
    }

    @Test
    fun loginModeOnlyNeedsFourPasswordCharacters() {
        val activity = launch(isLogin = true, email = "me@example.com", password = "123")

        assertFalse(button(activity).isEnabled)
        passwordLayout(activity).editText!!.setText("1234")
        assertTrue(button(activity).isEnabled)
    }

    @Test
    fun emailFocusLossWithInvalidEmailShowsError() {
        val activity = launch(email = "bad")
        val editText = emailLayout(activity).editText!!

        editText.onFocusChangeListener.onFocusChange(editText, false)

        assertEquals(activity.getString(R.string.simperium_error_email), emailLayout(activity).error)
    }

    @Test
    fun emailFocusLossWithValidEmailClearsError() {
        val activity = launch(email = "bad")
        val editText = emailLayout(activity).editText!!
        editText.onFocusChangeListener.onFocusChange(editText, false)
        assertNotNull(emailLayout(activity).error)

        editText.setText("good@example.com")
        editText.onFocusChangeListener.onFocusChange(editText, false)

        assertNull(emailLayout(activity).error)
    }

    @Test
    fun emailFocusGainClearsError() {
        val activity = launch(email = "bad")
        val editText = emailLayout(activity).editText!!
        editText.onFocusChangeListener.onFocusChange(editText, false)
        assertNotNull(emailLayout(activity).error)

        editText.onFocusChangeListener.onFocusChange(editText, true)

        assertNull(emailLayout(activity).error)
    }

    @Test
    fun emailTextChangeClearsInlineErrorImmediatelyAndWhitespaceEmailEnablesButton() {
        val activity = launch(isLogin = true, email = "user@", password = "hunter22")
        val editText = emailLayout(activity).editText!!
        editText.onFocusChangeListener.onFocusChange(editText, false)
        assertEquals(activity.getString(R.string.simperium_error_email), emailLayout(activity).error)

        editText.setText(" user@example.com ")

        assertNull(emailLayout(activity).error)
        assertTrue(button(activity).isEnabled)
    }

    @Test
    fun loginSubmitTrimsEmailButPreservesLeadingAndTrailingSpacesInPassword() {
        setNetworkAvailable(true)
        val activity = launch(isLogin = true, email = "  me@example.com  ", password = "  hunter22  ")

        assertTrue(button(activity).isEnabled)
        button(activity).performClick()

        verify(simperium).authorizeUser(eq("me@example.com"), eq("  hunter22  "), any())
    }

    @Test
    fun keyboardNextMovesFocusToPasswordAndKeyboardDoneSubmitsValidLogin() {
        setNetworkAvailable(true)
        val activity = launch(isLogin = true, email = "  me@example.com  ", password = "hunter22")
        val emailEditText = emailLayout(activity).editText!!
        val passwordEditText = passwordLayout(activity).editText!!

        assertEquals(EditorInfo.IME_ACTION_NEXT, emailEditText.imeOptions)
        assertEquals(EditorInfo.IME_ACTION_DONE, passwordEditText.imeOptions)

        emailEditText.onEditorAction(EditorInfo.IME_ACTION_NEXT)
        assertTrue(passwordEditText.isFocused)

        passwordEditText.onEditorAction(EditorInfo.IME_ACTION_DONE)
        verify(simperium).authorizeUser(eq("me@example.com"), eq("hunter22"), any())
    }

    @Test
    fun keyboardDoneOnPasswordWithInvalidEmailShowsInlineEmailErrorWithoutSubmitting() {
        setNetworkAvailable(true)
        val activity = launch(isLogin = true, email = "user@", password = "hunter22")

        passwordLayout(activity).editText!!.onEditorAction(EditorInfo.IME_ACTION_DONE)

        assertEquals(activity.getString(R.string.simperium_error_email), emailLayout(activity).error)
        verify(simperium, never()).authorizeUser(any(), any(), any())
    }

    @Test
    fun passwordFocusLossWithShortPasswordShowsError() {
        val activity = launch(password = "short")
        val editText = passwordLayout(activity).editText!!

        editText.onFocusChangeListener.onFocusChange(editText, false)

        assertEquals(activity.getString(R.string.simperium_error_password), passwordLayout(activity).error)
    }

    @Test
    fun passwordFocusGainClearsErrorAndValidLossLeavesItCleared() {
        val activity = launch(password = "short")
        val editText = passwordLayout(activity).editText!!
        editText.onFocusChangeListener.onFocusChange(editText, false)
        assertNotNull(passwordLayout(activity).error)

        editText.onFocusChangeListener.onFocusChange(editText, true)
        assertNull(passwordLayout(activity).error)

        editText.setText("longenough")
        editText.onFocusChangeListener.onFocusChange(editText, false)
        assertNull(passwordLayout(activity).error)
    }

    // endregion

    // region submit

    @Test
    fun submitWithoutNetworkShowsNetworkError() {
        setNetworkAvailable(false)
        val activity = launch(isLogin = true, email = "me@example.com", password = "hunter22")

        button(activity).performClick()

        assertEquals(activity.getString(R.string.simperium_dialog_message_network), dialogMessage())
        assertEquals(activity.getString(R.string.simperium_dialog_title_error), dialogTitle())
        verify(simperium, never()).authorizeUser(any(), any(), any())
    }

    @Test
    fun loginSubmitAuthorizesWithSimperiumAndShowsProgress() {
        setNetworkAvailable(true)
        val activity = launch(isLogin = true, email = "me@example.com", password = "hunter22")

        button(activity).performClick()

        verify(simperium).authorizeUser(eq("me@example.com"), eq("hunter22"), any())
        verify(simperium, never()).createUser(any(), any(), any())
        assertNotNull(progressDialog(activity))
    }

    @Test
    fun loginSubmitWithShortPasswordShowsMinimumLengthDialogWithoutCallingSimperium() {
        setNetworkAvailable(true)
        val activity = launch(isLogin = true, email = "me@example.com", password = "123")

        button(activity).performClick()

        assertEquals(
            activity.getString(R.string.simperium_dialog_message_password_login, 4),
            dialogMessage()
        )
        verify(simperium, never()).authorizeUser(any(), any(), any())
    }

    @Test
    fun signupSubmitCreatesUserAndShowsProgress() {
        setNetworkAvailable(true)
        val activity = launch(email = "me@example.com", password = "hunter22")

        button(activity).performClick()

        verify(simperium).createUser(eq("me@example.com"), eq("hunter22"), any())
        assertNotNull(progressDialog(activity))
    }

    @Test
    fun signupSubmitRejectsPasswordEqualToEmail() {
        setNetworkAvailable(true)
        val activity = launch(email = "me@example.com", password = "me@example.com")

        button(activity).performClick()

        assertEquals(activity.getString(R.string.simperium_dialog_message_password, 8), dialogMessage())
        verify(simperium, never()).createUser(any(), any(), any())
    }

    @Test
    fun signupSubmitRejectsPasswordContainingTabOrNewline() {
        setNetworkAvailable(true)
        val activity = launch(email = "me@example.com", password = "abcd\tefgh")

        button(activity).performClick()

        assertEquals(activity.getString(R.string.simperium_dialog_message_password, 8), dialogMessage())
        verify(simperium, never()).createUser(any(), any(), any())
    }

    // endregion

    // region auth listener

    @Test
    fun existingAccountFailureShowsExistingAccountDialogAndHidesProgress() {
        val activity = submitAndCaptureListener(login = false)

        fail(FailureType.EXISTING_ACCOUNT, "exists")

        assertEquals(activity.getString(R.string.simperium_dialog_message_signup_existing), dialogMessage())
        assertNull(progressDialog(activity))
    }

    @Test
    fun compromisedPasswordFailureShowsCompromisedDialog() {
        val activity = submitAndCaptureListener(login = true)

        fail(FailureType.COMPROMISED_PASSWORD, "pwned")

        assertEquals(activity.getString(R.string.simperium_compromised_password), dialogTitle())
        assertEquals(activity.getString(R.string.simperium_compromised_password_message), dialogMessage())
    }

    @Test
    fun unverifiedAccountFailureShowsVerificationDialog() {
        val activity = submitAndCaptureListener(login = true)

        fail(FailureType.UNVERIFIED_ACCOUNT, "unverified")

        assertEquals(activity.getString(com.simperium.R.string.simperium_account_verification), dialogTitle())
        assertEquals(activity.getString(com.simperium.R.string.simperium_account_verification_message), dialogMessage())
    }

    @Test
    fun tooManyRequestsFailureShowsTooManyAttemptsMessage() {
        val activity = submitAndCaptureListener(login = true)

        fail(FailureType.TOO_MANY_REQUESTS, "slow down")

        assertEquals(activity.getString(R.string.simperium_too_many_attempts), dialogMessage())
    }

    @Test
    fun invalidAccountFailureShowsLoginMessageInLoginMode() {
        val activity = submitAndCaptureListener(login = true)

        fail(FailureType.INVALID_ACCOUNT, "bad")

        assertEquals(activity.getString(com.simperium.R.string.simperium_dialog_message_login), dialogMessage())
    }

    @Test
    fun invalidAccountFailureShowsSignupMessageInSignupMode() {
        val activity = submitAndCaptureListener(login = false)

        fail(FailureType.INVALID_ACCOUNT, "bad")

        assertEquals(activity.getString(com.simperium.R.string.simperium_dialog_message_signup), dialogMessage())
    }

    @Test
    fun successWithValidCredentialsAuthorizesUserSavesItAndFinishesWithResultOk() {
        val activity = submitAndCaptureListener(login = false)
        val provider = mock<AuthProvider>()
        val user = User("me@example.com", "hunter22", null)

        succeed(user, provider)

        assertEquals(User.Status.AUTHORIZED, user.status)
        assertEquals("token-1", user.accessToken)
        assertEquals("uid-1", user.userId)
        verify(provider).saveUser(user)
        assertTrue(activity.isFinishing)
        assertEquals(-1, shadowOf(activity).resultCode)
        assertNull(progressDialog(activity))
    }

    @Test
    fun successWhenTypedLoginPasswordIsUnderEightCharsDeauthorizesUserAndOffersReset() {
        val activity = submitAndCaptureListener(login = true, password = "pass")
        val provider = mock<AuthProvider>()
        val user = User("me@example.com", "pass", null)

        succeed(user, provider)

        assertEquals(User.Status.NOT_AUTHORIZED, user.status)
        assertEquals("", user.accessToken)
        assertEquals("", user.userId)
        verify(provider).saveUser(user)
        assertFalse(activity.isFinishing)
        assertEquals(activity.getString(R.string.simperium_dialog_message_login_reset, 8), dialogMessage())
    }

    @Test
    fun successValidityChecksTheTypedPasswordLengthNotTheLengthOfTheUserPassword() {
        // Pins current behaviour: a long typed password passes even if the user object carries a short one.
        val activity = submitAndCaptureListener(login = true)
        val provider = mock<AuthProvider>()
        val user = User("me@example.com", "pass", null)

        succeed(user, provider)

        assertEquals(User.Status.AUTHORIZED, user.status)
        assertTrue(activity.isFinishing)
    }

    // endregion

    // region options and dialogs

    @Test
    fun homeMenuItemGoesBackAndIsConsumed() {
        val activity = launch()
        val item = mock<MenuItem> { on { itemId } doReturn android.R.id.home }

        assertTrue(activity.onOptionsItemSelected(item))
        assertTrue(activity.isFinishing)
    }

    @Test
    fun otherMenuItemsFallThroughToSuper() {
        val activity = launch()
        val item = mock<MenuItem> { on { itemId } doReturn 12345 }

        assertFalse(activity.onOptionsItemSelected(item))
        assertFalse(activity.isFinishing)
    }

    @Test
    fun errorDialogShowsMessageAndOkayDismissesIt() {
        val activity = launch()

        activity.error("boom")

        val dialog = latestDialog()
        assertEquals(activity.getString(R.string.simperium_dialog_title_error), dialogTitle())
        assertEquals("boom", dialogMessage())
        clickDialogButton(dialog, DialogInterface.BUTTON_POSITIVE)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(dialog.isShowing)
    }

    @Test
    fun existingAccountDialogLoginButtonRelaunchesCredentialsInLoginModeAndFinishes() {
        val activity = launch(email = "me@example.com", password = "hunter22")

        activity.existingAccount()
        clickDialogButton(latestDialog(), DialogInterface.BUTTON_POSITIVE)

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(NewCredentialsActivity::class.java.name, started.component!!.className)
        assertTrue(started.getBooleanExtra("EXTRA_IS_LOGIN", false))
        assertEquals("me@example.com", started.getStringExtra("android.intent.extra.EMAIL"))
        assertEquals("hunter22", started.getStringExtra("EXTRA_PASSWORD"))
        assertTrue(started.getBooleanExtra("EXTRA_AUTOMATE_LOGIN", false))
        assertTrue(activity.isFinishing)
    }

    @Test
    fun existingAccountDialogCancelDoesNotNavigate() {
        val activity = launch()

        activity.existingAccount()
        clickDialogButton(latestDialog(), DialogInterface.BUTTON_NEGATIVE)

        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun compromisedDialogChangePasswordShowsBrowserErrorWhenNoBrowserAndKeepsPassword() {
        val activity = launch(email = "me@example.com", password = "hunter22")

        activity.compromised()
        clickDialogButton(latestDialog(), DialogInterface.BUTTON_POSITIVE)

        assertEquals(activity.getString(R.string.simperium_dialog_title_error_browser), dialogTitle())
        assertEquals("hunter22", passwordLayout(activity).editText!!.text.toString())
    }

    @Test
    fun compromisedDialogNotNowDismissesWithoutNavigating() {
        val activity = launch()

        activity.compromised()
        val dialog = latestDialog()
        clickDialogButton(dialog, DialogInterface.BUTTON_NEGATIVE)

        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(dialog.isShowing)
    }

    @Test
    fun resetDialogButtonShowsBrowserErrorWhenNoBrowser() {
        val activity = submitAndCaptureListener(login = true, password = "pass")
        succeed(User("me@example.com", "pass", null), mock())

        clickDialogButton(latestDialog(), DialogInterface.BUTTON_POSITIVE)

        assertEquals(activity.getString(R.string.simperium_dialog_title_error_browser), dialogTitle())
    }

    @Test
    fun unverifiedDialogResendButtonRequestsVerificationEmailAndLogsSuccess() {
        val activity = launch(email = "me@example.com")
        mockStatic(AccountNetworkUtils::class.java).use { network ->
            activity.showUnverifiedAccountDialog()
            val handler = argumentCaptor<AccountVerificationEmailHandler>()

            clickDialogButton(latestDialog(), DialogInterface.BUTTON_POSITIVE)

            network.verify {
                AccountNetworkUtils.makeSendVerificationEmailRequest(eq("me@example.com"), handler.capture())
            }
            handler.firstValue.onSuccess("https://example.com/verify")
            handler.firstValue.onFailure(java.io.IOException("offline"), "https://example.com/verify")
        }

        val log = AppLog.get()
        assertTrue(log.contains("Email sent (200 - https://example.com/verify)"))
        assertTrue(log.contains("Verification email error (offline - https://example.com/verify)"))
    }

    @Test
    fun unverifiedDialogOkayDismissesWithoutSendingEmail() {
        val activity = launch(email = "me@example.com")
        mockStatic(AccountNetworkUtils::class.java).use { network ->
            activity.showUnverifiedAccountDialog()
            val dialog = latestDialog()

            clickDialogButton(dialog, DialogInterface.BUTTON_NEGATIVE)

            network.verify({ AccountNetworkUtils.makeSendVerificationEmailRequest(any(), any()) }, never())
            assertFalse(dialog.isShowing)
        }
    }

    @Test
    fun footerClickInSignupModeOpensTermsUrlWhenBrowserInstalled() {
        installBrowser()
        val activity = launch()

        footer(activity).performClick()

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(activity.getString(R.string.simperium_footer_signup_url), started.dataString)
    }

    @Test
    fun footerClickWithoutBrowserShowsBrowserDialogAndCopyUrlPutsUrlOnClipboard() {
        val activity = launch()

        footer(activity).performClick()

        assertEquals(activity.getString(R.string.simperium_dialog_title_error_browser), dialogTitle())
        assertEquals(activity.getString(R.string.simperium_error_browser), dialogMessage())
        clickDialogButton(latestDialog(), DialogInterface.BUTTON_NEUTRAL)

        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip!!
        assertEquals(activity.getString(R.string.simperium_footer_signup_url), clip.getItemAt(0).text.toString())
        assertEquals(activity.getString(R.string.app_name), clip.description.label.toString())
        assertEquals(
            activity.getString(R.string.simperium_error_browser_copy_success),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun browserDialogOkayDismissesWithoutCopying() {
        val activity = launch()
        footer(activity).performClick()
        val dialog = latestDialog()

        clickDialogButton(dialog, DialogInterface.BUTTON_POSITIVE)

        assertFalse(dialog.isShowing)
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertNull(clipboard.primaryClip)
    }

    @Test
    fun hideDialogProgressDismissesProgressFragmentAndIsIdempotent() {
        setNetworkAvailable(true)
        val activity = launch(email = "me@example.com", password = "hunter22")
        button(activity).performClick()
        assertNotNull(progressDialog(activity))

        activity.hideProgress()
        activity.hideProgress()

        assertNull(progressDialog(activity))
    }

    // endregion

    private lateinit var listener: AuthResponseListener

    private fun submitAndCaptureListener(login: Boolean, password: String = "hunter22"): TestActivity {
        setNetworkAvailable(true)
        val activity = if (login) {
            launch(isLogin = true, email = "me@example.com", password = password)
        } else {
            launch(email = "me@example.com", password = password)
        }
        button(activity).performClick()
        val captor = argumentCaptor<AuthResponseListener>()
        if (login) {
            verify(simperium).authorizeUser(any(), any(), captor.capture())
        } else {
            verify(simperium).createUser(any(), any(), captor.capture())
        }
        listener = captor.firstValue
        assertNotNull(progressDialog(activity))
        return activity
    }

    // The view model posts the result to the screen, on the main looper.
    private fun fail(type: FailureType, message: String) {
        listener.onFailure(User(), AuthException(type, message))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun succeed(user: User, provider: AuthProvider) {
        listener.onSuccess(user, "uid-1", "token-1", provider)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun intent(
        isLogin: Boolean? = null,
        email: String? = null,
        password: String? = null,
        hideEmail: Boolean = false,
        automate: Boolean = false
    ): Intent = Intent(application, TestActivity::class.java).apply {
        isLogin?.let { putExtra("EXTRA_IS_LOGIN", it) }
        email?.let { putExtra("android.intent.extra.EMAIL", it) }
        password?.let { putExtra("EXTRA_PASSWORD", it) }
        if (hideEmail) putExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD, true)
        if (automate) putExtra("EXTRA_AUTOMATE_LOGIN", true)
    }

    private fun launch(
        isLogin: Boolean? = null,
        email: String? = null,
        password: String? = null,
        hideEmail: Boolean = false,
        automate: Boolean = false
    ): TestActivity {
        val controller = Robolectric.buildActivity(
            TestActivity::class.java,
            intent(isLogin, email, password, hideEmail, automate)
        )
        controllers += controller
        return controller.setup().get()
    }

    private fun toolbarTitle(activity: TestActivity) =
        activity.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar).title.toString()

    private fun button(activity: TestActivity) = activity.findViewById<AppCompatButton>(R.id.button)

    private fun footer(activity: TestActivity) = activity.findViewById<TextView>(R.id.text_footer)

    private fun emailLayout(activity: TestActivity) = activity.findViewById<TextInputLayout>(R.id.input_email)

    private fun passwordLayout(activity: TestActivity) = activity.findViewById<TextInputLayout>(R.id.input_password)

    private fun progressDialog(activity: TestActivity) =
        activity.supportFragmentManager.also { it.executePendingTransactions() }
            .findFragmentByTag(SimplenoteProgressDialogFragment.TAG)

    private fun clickDialogButton(dialog: AlertDialog, which: Int) {
        dialog.getButton(which).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun latestDialog(): AlertDialog = ShadowDialog.getLatestDialog() as AlertDialog

    private fun dialogMessage(): String =
        latestDialog().findViewById<TextView>(android.R.id.message)!!.text.toString()

    private fun dialogTitle(): String =
        latestDialog().findViewById<TextView>(androidx.appcompat.R.id.alertTitle)!!.text.toString()

    private fun installBrowser() {
        val component = ComponentName("org.example.browser", "org.example.browser.BrowserActivity")
        val packageManager = shadowOf(application.packageManager)
        packageManager.addActivityIfNotPresent(component)
        packageManager.addIntentFilterForActivity(
            component,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addCategory(Intent.CATEGORY_BROWSABLE)
                addDataScheme("http")
                addDataScheme("https")
            }
        )
    }

    private fun setNetworkAvailable(available: Boolean) {
        val connectivityManager = application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork
        if (available) {
            val capabilities = ShadowNetworkCapabilities.newInstance()
            shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(connectivityManager).setNetworkCapabilities(network, capabilities)
        } else {
            shadowOf(connectivityManager).setNetworkCapabilities(network, null)
            shadowOf(connectivityManager).setActiveNetworkInfo(null)
        }
    }
}
