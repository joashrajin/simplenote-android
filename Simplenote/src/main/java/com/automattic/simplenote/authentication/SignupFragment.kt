package com.automattic.simplenote.authentication

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.viewModels
import com.automattic.simplenote.R
import com.automattic.simplenote.compose.SignupScreen
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.viewmodels.SignupUiState
import com.automattic.simplenote.viewmodels.SignupViewModel
import okhttp3.Request

class SignupFragment : MagicLinkableFragment() {
    private val viewModel: SignupViewModel by viewModels()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        authComposeView(inflater) {
            SignupScreen(
                email = emailState,
                onSignUp = ::onSignUpClicked,
                onTermsClick = ::openTerms,
            )
        }

    private fun onSignUpClicked(email: String) {
        if (NetworkUtils.isNetworkAvailable(requireContext())) {
            showProgressDialog(getString(R.string.simperium_dialog_progress_signing_up))
            LoginLinkRequests.record(requireContext(), email)
            signupUser(email)
        } else {
            showDialogError(getString(R.string.simperium_dialog_message_network))
        }
    }

    private fun openTerms() {
        val url = getString(com.simperium.R.string.simperium_footer_signup_url)
        BrowserUtils.launchBrowserOrShowError(requireContext(), url)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Observed with the view lifecycle so a result that arrives during a configuration change or while
        // the app is in the background is applied when the screen is started again.
        viewModel.signupUiState.observe(viewLifecycleOwner) { state ->
            when (state) {
                is SignupUiState.Success -> {
                    viewModel.resetState()
                    hideDialogProgress()
                    DisplayUtils.hideKeyboard(view)
                    showConfirmationScreen(state.email, true)
                }
                is SignupUiState.Error -> {
                    viewModel.resetState()
                    showDialogError(getString(R.string.dialog_message_signup_error))
                }
                is SignupUiState.Waiting -> Unit
            }
        }
    }

    private fun signupUser(email: String) {
        viewModel.signup(email, buildCall(email))
    }

    internal fun buildCall(email: String): Request = buildSignupRequest(email)

    companion object {
        private const val SIMPLENOTE_SIGNUP_PATH = "account/request-signup"

        internal fun buildSignupRequest(email: String): Request {
            val body = AccountNetworkUtils.buildJsonRequestBody(
                mapOf("username" to email)
            ) {
                "Cannot construct json with supplied email: $email"
            }
            return AccountNetworkUtils.buildPostRequest(SIMPLENOTE_SIGNUP_PATH, body)
        }
    }
}
