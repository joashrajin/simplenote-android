package com.automattic.simplenote.authentication

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.text.HtmlCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import com.automattic.simplenote.R
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.compose.isValidEmail
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.WordPressOAuthResult
import com.automattic.simplenote.utils.WordPressUtils
import com.automattic.simplenote.viewmodels.MagicLinkRequestUiState
import com.automattic.simplenote.viewmodels.RequestMagicLinkViewModel
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.AndroidEntryPoint
import net.openid.appauth.AuthorizationService

const val TAG = "SignInFragment"

@AndroidEntryPoint
class SignInFragment : MagicLinkableFragment() {

    val viewModel: RequestMagicLinkViewModel by viewModels()

    private var authState: String? = null

    private var emailField: EditText? = null

    private var authService: AuthorizationService? = null

    private var manualLoginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            activity?.finish()
        }
    }

    private var resultLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (data == null) {
            Log.d(TAG, "Result code does not match WordPressUtils.OAUTH_ACTIVITY_CODE, or data was null")
            return@registerForActivityResult
        }

        when (
            val authResult = WordPressUtils.handleAuthResult(
                activity?.application as? Simplenote,
                data,
                authState,
                true
            )
        ) {
            WordPressOAuthResult.Success -> {
                AnalyticsTracker.track(
                    Stat.WPCC_LOGIN_SUCCEEDED,
                    AnalyticsTracker.CATEGORY_USER,
                    "wpcc_login_succeeded_signin_activity"
                )
                activity?.finish()
            }
            is WordPressOAuthResult.Error -> {
                showDialogError(getString(authResult.messageRes))
            }
            WordPressOAuthResult.Ignored -> Unit
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authState = savedInstanceState?.getString(STATE_AUTH_STATE)
    }

    private fun inflateLayout(inflater: LayoutInflater, container: ViewGroup?): View {
        val view = inflater.inflate(R.layout.fragment_login, container, false)

        val loginWithWordpress: Button? = view.findViewById(R.id.button_login_with_wordpress)
        loginWithWordpress?.setOnClickListener {
            val oauthRequest = WordPressUtils.createAuthorizationRequest()
            authState = oauthRequest.state

            authService = AuthorizationService(loginWithWordpress.context)
            authService?.getAuthorizationRequestIntent(oauthRequest.request)?.let {
                resultLauncher.launch(it)
            }

            AnalyticsTracker.track(
                Stat.WPCC_BUTTON_PRESSED,
                AnalyticsTracker.CATEGORY_USER,
                "wpcc_button_press_signin_activity"
            )
        }
        val manualLoginTextView = view.findViewById<TextView>(R.id.sign_in_login_manually)
        context?.let {
            val colorLink = Integer.toHexString(ContextCompat.getColor(it, R.color.text_link) and 16777215)
            manualLoginTextView.text = HtmlCompat.fromHtml(
                String.format(
                    getString(R.string.signin_login_with_email_manually),
                    "<span style=\"color:#", colorLink, "\">", "</span>"
                ),
                HtmlCompat.FROM_HTML_MODE_LEGACY
            )
        }
        manualLoginTextView.setOnClickListener {
            launchManualLogin(emailField?.text?.toString())
        }
        if (RestoredNotes.isAwaitingSignIn(view.context)) {
            view.findViewById<TextView>(R.id.restored_notes_notice).apply {
                text = RestoredNotes.signInNotice(context)
                visibility = View.VISIBLE
            }
        }
        return view
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        viewModel.magicLinkRequestUiState.observe(this.viewLifecycleOwner) { state ->
            when (state) {
                is MagicLinkRequestUiState.Loading -> {
                    showProgressDialog(getString(state.messageRes))
                }
                is MagicLinkRequestUiState.Error -> {
                    // Consume the error so a recreated view doesn't reopen the password screen or repeat the toast.
                    viewModel.resetState()
                    hideDialogProgress()
                    if (state.code == 429) {
                        launchManualLogin(emailField?.text?.toString())
                    }
                    Toast.makeText(context, getString(state.messageRes), Toast.LENGTH_LONG).show()
                }
                is MagicLinkRequestUiState.Success -> {
                    viewModel.resetState()
                    hideDialogProgress()
                    showConfirmationScreen(state.username, false)
                    AnalyticsTracker.track(
                        Stat.USER_REQUESTED_LOGIN_LINK,
                        AnalyticsTracker.CATEGORY_USER,
                        "user_requested_login_link"
                    )
                }

                else -> {
                    // no-ops
                }
            }
        }
        return inflateLayout(inflater, container).also(::initLoginButton)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        emailField = null
    }

    private fun initLoginButton(view: View) {
        val email = (view.findViewById<View>(R.id.input_email) as TextInputLayout).editText ?: return
        emailField = email
        val loginButton = view.findViewById<Button>(R.id.button)
        loginButton.text = getString(R.string.magic_link_login)
        loginButton.isEnabled = isValidEmail(email.text)
        email.doAfterTextChanged { loginButton.isEnabled = isValidEmail(it.toString()) }
        loginButton.setOnClickListener { onLoginClicked() }
    }

    private fun onLoginClicked() {
        if (NetworkUtils.isNetworkAvailable(requireContext())) {
            val email = emailField?.text?.toString().orEmpty()
            LoginLinkRequests.record(requireContext(), email)
            viewModel.requestLogin(email)
        } else {
            showDialogError(getString(R.string.simperium_dialog_message_network))
        }
    }

    private fun launchManualLogin(username: String?) {
        val intent = Intent(requireActivity(), NewCredentialsActivity::class.java)
        intent.putExtra("EXTRA_IS_LOGIN", true)
        if (!username.isNullOrBlank()) {
            intent.putExtra(Intent.EXTRA_EMAIL, username)
            intent.putExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD, true)
        }
        manualLoginLauncher.launch(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_AUTH_STATE, authState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        super.onDestroy()
        resultLauncher.unregister()
        manualLoginLauncher.unregister()
        authService?.dispose()
    }

    companion object {
        private const val STATE_AUTH_STATE = "STATE_AUTH_STATE"

        fun showLoginWithPassword(activity: Activity?, username: String?) {
            activity?.let { act ->
                val intent = Intent(act, NewCredentialsActivity::class.java)
                intent.putExtra("EXTRA_IS_LOGIN", true)
                if (!username.isNullOrBlank()) {
                    intent.putExtra(Intent.EXTRA_EMAIL, username)
                    intent.putExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD, true)
                }
                activity.startActivity(intent)
                act.finish()
            }
        }
    }

}
