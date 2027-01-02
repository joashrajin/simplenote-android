package com.automattic.simplenote.authentication

import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Patterns
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.view.View.OnFocusChangeListener
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.text.HtmlCompat
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.BuildConfig
import com.automattic.simplenote.R
import com.automattic.simplenote.ThemedAppCompatActivity
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.utils.SystemBarUtils
import com.automattic.simplenote.utils.getColorStr
import com.automattic.simplenote.viewmodels.NewCredentialsViewModel
import com.automattic.simplenote.viewmodels.NewCredentialsViewModel.AuthResult
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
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
        const val AUTOFILL_HINT_NEW_PASSWORD: String = "newPassword"
        private const val STATE_EMAIL_FIELD_REVEALED: String = "STATE_EMAIL_FIELD_REVEALED"
    }
    private var button: AppCompatButton? = null
    private var simperium: Simperium? = null
    private var missingEmailMessage: TextView? = null
    private var changeEmailButton: Button? = null
    private var inputEmail: TextInputLayout? = null
    private var inputPassword: TextInputLayout? = null
    private var isEmailFieldRevealed: Boolean = false
    protected var isLogin: Boolean = false

    // Holds the Simperium listener so a result that lands after a configuration change reaches this instance.
    private val viewModel: NewCredentialsViewModel by viewModels()

    @SuppressLint("RestrictedApi")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        this.setContentView(R.layout.new_activity_credentials)

        try {
            this.simperium = Simperium.getInstance()
        } catch (e: SimperiumNotInitializedException) {
            Logger.log("Can't create CredentialsActivity", e)
        }

        if (this.intent.extras != null && this.intent.hasExtra("EXTRA_IS_LOGIN")) {
            this.isLogin = this.intent.getBooleanExtra("EXTRA_IS_LOGIN", false)
        }

        if (BuildConfig.DEBUG && isLogin) {
            inputEmail = findViewById<View>(R.id.input_email) as TextInputLayout
            inputEmail?.editText?.setText(BuildConfig.LOGIN_EMAIL)
            inputPassword = findViewById<View>(R.id.input_password) as TextInputLayout
            inputPassword?.editText?.setText(BuildConfig.LOGIN_PASSWORD)
        }

        val toolbar = findViewById<View>(R.id.toolbar) as Toolbar
        toolbar.setTitle(if (this.isLogin) R.string.simperium_button_login else R.string.simperium_button_signup)
        this.setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowHomeEnabled(true)

        isEmailFieldRevealed = savedInstanceState?.getBoolean(STATE_EMAIL_FIELD_REVEALED, false) ?: false
        missingEmailMessage = findViewById(R.id.login_with_password_email_message)
        changeEmailButton = findViewById(R.id.login_with_password_change_email)
        inputEmail = findViewById<View>(R.id.input_email) as TextInputLayout
        if (inputEmail?.editText != null) {
            if (this.intent.extras != null && this.intent.hasExtra("android.intent.extra.EMAIL")) {
                inputEmail?.editText?.setText(this.intent.getStringExtra("android.intent.extra.EMAIL")?.trim())
            }

            inputEmail?.editText?.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) {
                    inputEmail?.error = null
                    setButtonState()
                }

                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                }

                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                }
            })
            inputEmail?.editText?.onFocusChangeListener =
                OnFocusChangeListener { _, hasFocus ->
                    inputEmail?.let {
                        val trimmedEmail = getTrimmedEmail()
                        if (!hasFocus && trimmedEmail.isNotEmpty() && !isValidEmail(trimmedEmail)) {
                            it.error = getString(R.string.simperium_error_email)
                        } else {
                            it.error = null
                        }
                    }
                }
            inputEmail?.editText?.setOnEditorActionListener { _, actionId, event ->
                val isEnterKey = actionId == EditorInfo.IME_NULL &&
                    event?.action == KeyEvent.ACTION_DOWN &&
                    event.keyCode == KeyEvent.KEYCODE_ENTER
                when {
                    actionId == EditorInfo.IME_ACTION_NEXT || isEnterKey -> {
                        val trimmedEmail = getTrimmedEmail()
                        if (trimmedEmail.isNotEmpty() && !isValidEmail(trimmedEmail)) {
                            inputEmail?.error = getString(R.string.simperium_error_email)
                        } else {
                            inputEmail?.error = null
                        }
                        inputPassword?.editText?.requestFocus()
                        true
                    }
                    actionId == EditorInfo.IME_ACTION_DONE -> {
                        val trimmedEmail = getTrimmedEmail()
                        when {
                            trimmedEmail.isNotEmpty() && !isValidEmail(trimmedEmail) -> {
                                inputEmail?.error = getString(R.string.simperium_error_email)
                            }
                            isValidEmail(trimmedEmail) && isValidPasswordLength(isLogin) -> {
                                inputEmail?.error = null
                                submitCredentials()
                            }
                            else -> {
                                inputPassword?.editText?.requestFocus()
                            }
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        intent?.let {
            val email = intent.getStringExtra("android.intent.extra.EMAIL")?.trim().orEmpty()
            val hideEmailField = it.getBooleanExtra(PREF_HIDE_EMAIL_FIELD, false)
            if (missingEmailMessage != null && hideEmailField && !isEmailFieldRevealed && isValidEmail(email)) {
                missingEmailMessage?.visibility = View.VISIBLE
                changeEmailButton?.visibility = View.VISIBLE
                inputEmail?.visibility = View.GONE

                val colorLink = getColorStr(R.color.text_link)
                val boldEmail = "<b><font color=\"#${colorLink}\">${email}</font></b>"
                missingEmailMessage?.text = HtmlCompat.fromHtml(
                    String.format(
                        getString(R.string.login_with_password_message),
                        boldEmail
                    ),
                    HtmlCompat.FROM_HTML_MODE_LEGACY
                )
            }
        }
        changeEmailButton?.setOnClickListener {
            revealEmailField()
        }

        this.inputPassword = findViewById<View>(R.id.input_password) as TextInputLayout
        if (inputPassword!!.editText != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                inputPassword?.editText?.setAutofillHints(
                    if (isLogin) View.AUTOFILL_HINT_PASSWORD else AUTOFILL_HINT_NEW_PASSWORD
                )
            }
            if (this.intent.extras != null && this.intent.hasExtra("EXTRA_PASSWORD")) {
                inputPassword?.editText?.setText(this.intent.getStringExtra("EXTRA_PASSWORD"))
            }

            inputPassword?.editText?.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) {
                    inputPassword?.error = null
                    setButtonState()
                }

                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                }

                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                }
            })
            inputPassword?.editText?.onFocusChangeListener =
                OnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) {
                        inputPassword?.error = null
                    } else if (!isValidPasswordLength(isLogin)) {
                        inputPassword?.error = getString(R.string.simperium_error_password)
                    }
                }
            inputPassword?.editText?.setOnEditorActionListener { _, actionId, event ->
                val isSubmitAction = actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_GO ||
                    (
                        actionId == EditorInfo.IME_NULL &&
                            event?.action == KeyEvent.ACTION_DOWN &&
                            event.keyCode == KeyEvent.KEYCODE_ENTER
                        )
                if (!isSubmitAction) {
                    return@setOnEditorActionListener false
                }
                val trimmedEmail = getTrimmedEmail()
                val emailValid = isValidEmail(trimmedEmail)
                val passwordValid = isValidPasswordLength(isLogin)
                if (emailValid && passwordValid) {
                    inputEmail?.error = null
                    inputPassword?.error = null
                    submitCredentials()
                } else {
                    if (!emailValid && trimmedEmail.isNotEmpty()) {
                        inputEmail?.error = getString(R.string.simperium_error_email)
                    }
                    if (!passwordValid) {
                        inputPassword?.error = getString(R.string.simperium_error_password)
                    }
                }
                true
            }
        }

        this.button = findViewById<View>(R.id.button) as AppCompatButton
        button?.setText(
            if (this.isLogin) R.string.simperium_button_login else R.string.simperium_button_signup
        )
        button?.setOnClickListener {
            submitCredentials()
        }
        val colorLink = Integer.toHexString(ContextCompat.getColor(this, R.color.text_link) and 16777215)
        val footer = findViewById<View>(R.id.text_footer) as TextView
        footer.text = HtmlCompat.fromHtml(
            String.format(
                if (this.isLogin) this.resources.getString(R.string.simperium_footer_login) else this.resources.getString(
                    R.string.simperium_footer_signup
                ), "<span style=\"color:#", colorLink, "\">", "</span>"
            ),
            HtmlCompat.FROM_HTML_MODE_LEGACY
        )
        footer.setOnClickListener {
            inputEmail?.let {
                val url: String =
                    if (isLogin) getString(
                        R.string.simperium_footer_login_url,
                        URLEncoder.encode(getTrimmedEmail(), "UTF-8")
                    ) else getString(R.string.simperium_footer_signup_url)
                BrowserUtils.launchBrowserOrShowError(this, url)
            }
        }
        this.setButtonState()
        if (savedInstanceState != null) {
            this.setEditTextString(inputEmail, savedInstanceState.getString("STATE_EMAIL", ""))
            this.setEditTextString(inputPassword, savedInstanceState.getString("STATE_PASSWORD", ""))
        }

        if (this.intent.extras != null && this.intent.hasExtra("EXTRA_AUTOMATE_LOGIN") && this.intent.getBooleanExtra(
                "EXTRA_AUTOMATE_LOGIN",
                false
            )
        ) {
            Handler(Looper.getMainLooper()).postDelayed({ startLogin() }, 600L)
        }

        // Edge-to-edge comes from ThemedAppCompatActivity; wire this screen's insets.
        SystemBarUtils.applyInsets(
            findViewById(R.id.main_parent_view),
            toolbar,
            findViewById(R.id.content_view)
        )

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

    protected fun handleResponseSuccess(user: User, userId: String?, token: String?, provider: AuthProvider) {
        this.runOnUiThread {
            hideDialogProgress()
            val inputMethodManager =
                getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            inputMethodManager.hideSoftInputFromWindow(button?.windowToken, 0)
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

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressedDispatcher.onBackPressed()
            return true
        } else {
            return super.onOptionsItemSelected(item)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("STATE_EMAIL", this.getEditTextString(inputEmail!!))
        outState.putString("STATE_PASSWORD", this.getEditTextString(inputPassword!!))
        outState.putBoolean(STATE_EMAIL_FIELD_REVEALED, isEmailFieldRevealed)
    }

    private fun revealEmailField() {
        isEmailFieldRevealed = true
        missingEmailMessage?.visibility = View.GONE
        changeEmailButton?.visibility = View.GONE
        inputEmail?.visibility = View.VISIBLE
        val trimmedEmail = getTrimmedEmail()
        inputEmail?.editText?.let { editText ->
            if (editText.text.toString() != trimmedEmail) {
                editText.setText(trimmedEmail)
            }
            editText.setSelection(editText.text?.length ?: 0)
            editText.requestFocus()
            val inputMethodManager = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            inputMethodManager?.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun submitCredentials() {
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

    private fun clearPassword() {
        if (inputPassword!!.editText != null) {
            inputPassword!!.editText!!.text.clear()
        }
    }

    private fun getEditTextString(inputLayout: TextInputLayout?): String {
        if (inputLayout == null) return ""
        return if (inputLayout.editText != null) inputLayout.editText!!.text.toString() else ""
    }

    private fun getTrimmedEmail(): String = getEditTextString(inputEmail).trim()

    protected fun hideDialogProgress() {
        SimplenoteProgressDialogFragment.dismiss(supportFragmentManager)
    }

    private fun isValidEmail(text: String): Boolean {
        return Patterns.EMAIL_ADDRESS.matcher(text.trim()).matches()
    }

    private fun isValidPassword(email: String, password: String): Boolean {
        return this.isValidPasswordLength(this.isLogin) && !PATTERN_NEWLINES_RETURNS_TABS.matcher(password)
            .find() && !email.contentEquals(password)
    }

    private fun isValidPasswordLength(isLogin: Boolean): Boolean {
        return inputPassword!!.editText != null &&
                (if (isLogin) getEditTextString(inputPassword).length >= PASSWORD_LENGTH_LOGIN else getEditTextString(
                    inputPassword
                ).length >= PASSWORD_LENGTH_MINIMUM)
    }

    private fun isValidPasswordLogin(): Boolean {
        return this.isValidPasswordLength(this.isLogin)
    }

    private fun setButtonState() {
        button!!.isEnabled =
            (inputEmail!!.editText != null) && (inputPassword!!.editText != null) && this.isValidEmail(
                getTrimmedEmail()
            ) && this.isValidPasswordLength(this.isLogin)
    }

    private fun setEditTextString(inputLayout: TextInputLayout?, text: String) {
        if (inputLayout?.editText != null) {
            inputLayout.editText?.setText(text)
        }
    }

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
                intent.putExtra(
                    "android.intent.extra.EMAIL",
                    getTrimmedEmail()
                )
                intent.putExtra(
                    "EXTRA_PASSWORD",
                    getEditTextString(inputPassword)
                )
                intent.putExtra("EXTRA_AUTOMATE_LOGIN", true)
                startActivity(intent)
                finish()
            }.show()
    }

    private fun launchPasswordResetBrowser() {
        try {
            val url: String = getString(
                R.string.simperium_dialog_button_reset_url,
                URLEncoder.encode(getTrimmedEmail(), "UTF-8")
            )
            if (BrowserUtils.isBrowserInstalled(this)) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                clearPassword()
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
        val email = getTrimmedEmail()
        val password = this.getEditTextString(inputPassword!!)
        if (this.isValidPasswordLogin()) {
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
        val email = getTrimmedEmail()
        val password = this.getEditTextString(inputPassword)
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

    protected fun getEmail(): String = getTrimmedEmail()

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
