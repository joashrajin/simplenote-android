package com.automattic.simplenote.authentication

import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.BuildConfig
import com.automattic.simplenote.R
import com.automattic.simplenote.ThemedAppCompatActivity
import com.automattic.simplenote.compose.CredentialsForm
import com.automattic.simplenote.compose.NewCredentialsScreen
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.compose.emailAddress
import com.automattic.simplenote.compose.isValidEmail
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.NewCredentialsViewModel
import com.automattic.simplenote.viewmodels.NewCredentialsViewModel.AuthResult
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.simperium.Simperium
import com.simperium.SimperiumNotInitializedException
import com.simperium.client.AuthException
import com.simperium.client.AuthException.FailureType
import com.simperium.client.AuthProvider
import com.simperium.client.User
import com.simperium.util.Logger
import com.simperium.util.NetworkUtil
import java.io.UnsupportedEncodingException
import java.net.URLEncoder
import java.util.regex.Pattern

open class NewCredentialsActivity : ThemedAppCompatActivity() {
    companion object {
        val PATTERN_NEWLINES_RETURNS_TABS: Pattern = Pattern.compile("[\n\r\t]")
        const val PREF_HIDE_EMAIL_FIELD: String = "pref_hide_email_field"
        const val PASSWORD_LENGTH_LOGIN: Int = 4
        const val PASSWORD_LENGTH_MINIMUM: Int = 8
    }

    private var simperium: Simperium? = null
    protected var isLogin: Boolean = false

    /** What is in the fields, and how they are shown. */
    internal val form = CredentialsForm()

    // Holds the Simperium listener so a result that lands after a configuration change reaches this instance.
    private val viewModel: NewCredentialsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            this.simperium = Simperium.getInstance()
        } catch (e: SimperiumNotInitializedException) {
            Logger.log("Can't create CredentialsActivity", e)
        }

        if (this.intent.extras != null && this.intent.hasExtra("EXTRA_IS_LOGIN")) {
            this.isLogin = this.intent.getBooleanExtra("EXTRA_IS_LOGIN", false)
        }

        if (BuildConfig.DEBUG && isLogin) {
            form.email.setTextAndPlaceCursorAtEnd(BuildConfig.LOGIN_EMAIL)
            form.password.setTextAndPlaceCursorAtEnd(BuildConfig.LOGIN_PASSWORD)
        }
        val email = intent.getStringExtra(Intent.EXTRA_EMAIL)?.trim()
        email?.let { form.email.setTextAndPlaceCursorAtEnd(it) }
        intent.getStringExtra("EXTRA_PASSWORD")?.let { form.password.setTextAndPlaceCursorAtEnd(it) }
        savedInstanceState?.let(form::restore)

        // The address is only named, in place of its field, when the screen before knows which account this is.
        val accountEmail = email?.takeIf {
            intent.getBooleanExtra(PREF_HIDE_EMAIL_FIELD, false) && isValidEmail(it)
        }
        setContent {
            SimplenoteTheme {
                NewCredentialsScreen(
                    form = form,
                    isLogin = isLogin,
                    minimumPasswordLength = minimumPasswordLength(isLogin),
                    accountEmail = accountEmail,
                    onNavigateBack = { onBackPressedDispatcher.onBackPressed() },
                    onSubmit = ::submit,
                    onFooterClick = ::openFooterLink,
                )
            }
        }

        if (this.intent.extras != null && this.intent.hasExtra("EXTRA_AUTOMATE_LOGIN") && this.intent.getBooleanExtra(
                "EXTRA_AUTOMATE_LOGIN",
                false
            )
        ) {
            Handler(Looper.getMainLooper()).postDelayed({ startLogin() }, 600L)
        }

        // Lifecycle-aware, so the result is handled by the screen that is showing, once it is started.
        viewModel.authResult.observe(this) { result ->
            when (result) {
                is AuthResult.Success -> {
                    viewModel.consumeAuthResult()
                    handleResponseSuccess(result.user, result.userId, result.token, result.provider)
                }
                is AuthResult.Failure -> {
                    viewModel.consumeAuthResult()
                    handleResponseFailure(result.error)
                }
                null -> Unit
            }
        }
        viewModel.verificationEmailSent.observe(this) { sent ->
            if (sent != null) {
                viewModel.consumeVerificationEmailResult()
                handleVerificationEmailResult(sent)
            }
        }
    }

    private fun submit() {
        if (NetworkUtil.isNetworkAvailable(this)) {
            if (isLogin) {
                startLogin()
            } else {
                startSignup()
            }
        } else {
            showDialogError(getString(R.string.simperium_dialog_message_network))
        }
    }

    private fun openFooterLink() {
        val url = if (isLogin) {
            getString(R.string.simperium_footer_login_url, URLEncoder.encode(getEmail(), "UTF-8"))
        } else {
            getString(R.string.simperium_footer_signup_url)
        }
        BrowserUtils.launchBrowserOrShowError(this, url)
    }

    protected fun handleResponseSuccess(user: User, userId: String?, token: String?, provider: AuthProvider) {
        this.runOnUiThread {
            hideDialogProgress()
            DisplayUtils.hideKeyboard(window.decorView)
            if (isValidPassword(user.email, user.password) && isValidPasswordLength(false)) {
                if (!AccountStreams.prepareSignIn(AccountStreams.accountRepository(this), user.email)) {
                    showDialogError(getString(R.string.magic_link_general_error))
                    return@runOnUiThread
                }
                user.status = User.Status.AUTHORIZED
                user.accessToken = token
                user.userId = userId
                provider.saveUser(user)
                RestoredNotes.forget(this)
                setResult(-1)
                finish()
            } else {
                user.status = User.Status.NOT_AUTHORIZED
                // An empty token would count as a login that was rejected, which leads to a logout.
                user.accessToken = if (RestoredNotes.isKept(this)) null else ""
                user.userId = ""
                provider.saveUser(user)
                showDialogErrorLoginReset()
            }
        }
    }

    private fun handleResponseFailure(error: AuthException) {
        val defaultMessage = getString(
            if (isLogin) {
                com.simperium.R.string.simperium_dialog_message_login
            } else {
                com.simperium.R.string.simperium_dialog_message_signup
            }
        )
        when (error.failureType) {
            FailureType.EXISTING_ACCOUNT -> showDialogErrorExistingAccount()
            FailureType.COMPROMISED_PASSWORD -> showCompromisedPasswordDialog()
            FailureType.UNVERIFIED_ACCOUNT -> showUnverifiedAccountDialog()
            FailureType.TOO_MANY_REQUESTS -> showDialogError(getString(R.string.simperium_too_many_attempts))
            FailureType.INVALID_ACCOUNT -> showDialogError(defaultMessage)
            else -> showDialogError(defaultMessage)
        }
        Logger.log(error.message, error)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        form.save(outState)
    }

    protected fun hideDialogProgress() {
        SimplenoteProgressDialogFragment.dismiss(supportFragmentManager)
    }

    private fun isValidPassword(email: String, password: String): Boolean {
        return this.isValidPasswordLength(this.isLogin) && !PATTERN_NEWLINES_RETURNS_TABS.matcher(password)
            .find() && !email.contentEquals(password)
    }

    private fun minimumPasswordLength(isLogin: Boolean): Int =
        if (isLogin) PASSWORD_LENGTH_LOGIN else PASSWORD_LENGTH_MINIMUM

    private fun isValidPasswordLength(isLogin: Boolean): Boolean =
        form.password.text.length >= minimumPasswordLength(isLogin)

    protected fun showDialogError(message: String?) {
        this.hideDialogProgress()
        MaterialAlertDialogBuilder(this).setTitle(R.string.simperium_dialog_title_error).setMessage(message)
            .setPositiveButton(R.string.simperium_okay, null as DialogInterface.OnClickListener?).show()
    }

    protected fun showDialogErrorExistingAccount() {
        this.hideDialogProgress()
        MaterialAlertDialogBuilder(this).setTitle(R.string.simperium_dialog_title_error)
            .setMessage(R.string.simperium_dialog_message_signup_existing)
            .setNegativeButton(R.string.cancel, null as DialogInterface.OnClickListener?)
            .setPositiveButton(R.string.simperium_button_login) { _, _ ->
                val intent = Intent(this, NewCredentialsActivity::class.java)
                intent.putExtra("EXTRA_IS_LOGIN", true)
                intent.putExtra("android.intent.extra.EMAIL", getEmail())
                intent.putExtra("EXTRA_PASSWORD", form.password.text.toString())
                intent.putExtra("EXTRA_AUTOMATE_LOGIN", true)
                startActivity(intent)
                finish()
            }.show()
    }

    private fun launchPasswordResetBrowser() {
        try {
            val url: String = getString(
                R.string.simperium_dialog_button_reset_url,
                URLEncoder.encode(getEmail(), "UTF-8")
            )
            if (BrowserUtils.isBrowserInstalled(this)) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                form.password.clearText()
            } else {
                BrowserUtils.showDialogErrorBrowser(this, url)
            }
        } catch (e: UnsupportedEncodingException) {
            throw RuntimeException("Unable to parse URL", e)
        }
    }

    private fun showDialogErrorLoginReset() {
        this.hideDialogProgress()
        MaterialAlertDialogBuilder(this).setTitle(R.string.simperium_dialog_title_error).setMessage(
            this.getString(R.string.simperium_dialog_message_login_reset, PASSWORD_LENGTH_MINIMUM)
        ).setNegativeButton(R.string.cancel, null as DialogInterface.OnClickListener?)
            .setPositiveButton(R.string.simperium_button_login_reset) { _, _ ->
                launchPasswordResetBrowser()
            }.show()
    }

    fun showUnverifiedAccountDialog() {
        hideDialogProgress()

        MaterialAlertDialogBuilder(this)
            .setTitle(com.simperium.R.string.simperium_account_verification)
            .setMessage(com.simperium.R.string.simperium_account_verification_message)
            .setNegativeButton(com.simperium.R.string.simperium_okay, null)
            .setPositiveButton(
                R.string.simperium_resend_verification_email
            ) { _, _ -> sendVerificationEmail() }
            .show()
    }

    protected fun showCompromisedPasswordDialog() {
        this.hideDialogProgress()
        MaterialAlertDialogBuilder(this).setTitle(R.string.simperium_compromised_password)
            .setMessage(R.string.simperium_compromised_password_message)
            .setNegativeButton(R.string.simperium_not_now, null as DialogInterface.OnClickListener?)
            .setPositiveButton(R.string.simperium_change_password) { _, _ ->
                launchPasswordResetBrowser()
            }.show()
    }

    private fun startLogin() {
        val email = getEmail()
        val password = form.password.text.toString()
        if (this.isValidPasswordLength(this.isLogin)) {
            SimplenoteProgressDialogFragment.show(
                supportFragmentManager,
                getString(R.string.simperium_dialog_progress_logging_in)
            )
            simperium?.authorizeUser(email, password, viewModel.authListener)
        } else {
            this.showDialogError(this.getString(R.string.simperium_dialog_message_password_login, PASSWORD_LENGTH_LOGIN))
        }
    }

    private fun startSignup() {
        val email = getEmail()
        val password = form.password.text.toString()
        if (this.isValidPassword(email, password)) {
            SimplenoteProgressDialogFragment.show(
                supportFragmentManager,
                getString(R.string.simperium_dialog_progress_signing_up)
            )
            simperium?.createUser(email, password, viewModel.authListener)
        } else {
            this.showDialogError(this.getString(R.string.simperium_dialog_message_password, PASSWORD_LENGTH_MINIMUM))
        }
    }

    /** The address as it is sent: without spaces around it. */
    protected fun getEmail(): String = form.email.emailAddress()

    private fun sendVerificationEmail() {
        if (!NetworkUtil.isNetworkAvailable(this)) {
            showDialogError(getString(R.string.simperium_dialog_message_network))
            return
        }
        SimplenoteProgressDialogFragment.show(
            supportFragmentManager,
            getString(R.string.sending_verification_email)
        )
        AccountNetworkUtils.makeSendVerificationEmailRequest(getEmail(), viewModel.verificationEmailHandler)
    }

    private fun handleVerificationEmailResult(sent: Boolean) {
        hideDialogProgress()
        if (sent) {
            Toast.makeText(this, R.string.toast_email_sent, Toast.LENGTH_LONG).show()
        } else {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.simperium_dialog_title_error)
                .setMessage(R.string.verification_email_send_error)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.retry) { _, _ -> sendVerificationEmail() }
                .show()
        }
    }
}
