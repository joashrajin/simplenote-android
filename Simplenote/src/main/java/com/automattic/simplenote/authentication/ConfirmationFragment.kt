package com.automattic.simplenote.authentication

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.text.htmlEncode
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.automattic.simplenote.R
import com.automattic.simplenote.compose.EmailSentScreen
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.ResendCooldownController
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.SignupUiState
import com.automattic.simplenote.viewmodels.SignupViewModel

class ConfirmationFragment : Fragment() {
    private val viewModel: SignupViewModel by viewModels()

    private var isResendEnabled by mutableStateOf(true)
    private var resendSecondsLeft by mutableStateOf<Int?>(null)
    private val resendCooldown = ResendCooldownController(
        onSecondsLeft = {
            isResendEnabled = false
            resendSecondsLeft = it
        },
        onFinished = {
            isResendEnabled = !viewModel.isResending
            resendSecondsLeft = null
        },
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        isResendEnabled = !viewModel.isResending
        resendSecondsLeft = null
        resendCooldown.restoreState(savedInstanceState)
        resendCooldown.resumeIfActive()
        viewModel.signupUiState.observe(viewLifecycleOwner, ::handleResendState)
        val message = confirmationMessage()
        val support = supportMessage()
        return authComposeView(inflater) {
            EmailSentScreen(
                message = message,
                support = support,
                isResendEnabled = isResendEnabled,
                resendSecondsLeft = resendSecondsLeft,
                onResend = ::resend,
                onChangeEmail = ::changeEmail,
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        resendCooldown.saveState(outState)
    }

    override fun onDestroyView() {
        resendCooldown.cancel()
        super.onDestroyView()
    }

    private fun confirmationMessage(): String {
        val args = arguments
        val isSignup = args?.getBoolean(IS_SIGNUP_KEY, true) ?: true
        val email = args?.getString(CONFIRMATION_EMAIL_KEY).orEmpty()
        val stringRes = if (isSignup) R.string.email_confirmation_text else R.string.magic_link_request_login_dialog
        return getString(stringRes, "<b>" + email.htmlEncode() + "</b>")
    }

    private fun supportMessage(): String {
        val supportEmail = getString(R.string.support_email)
        return getString(R.string.support_text, "<a href='mailto:$supportEmail'>$supportEmail</a>")
    }

    private fun resend() {
        if (viewModel.isResending || resendCooldown.isActive()) {
            return
        }
        val email = arguments?.getString(CONFIRMATION_EMAIL_KEY)
        if (email.isNullOrBlank()) {
            return
        }
        if (NetworkUtils.isNetworkAvailable(requireContext())) {
            viewModel.isResending = true
            isResendEnabled = false
            showProgressDialog(getString(R.string.simperium_dialog_progress_signing_up))
            LoginLinkRequests.record(requireContext(), email)
            viewModel.signup(email, SignupFragment.buildSignupRequest(email))
        } else {
            Toast.makeText(context, getString(R.string.simperium_dialog_message_network), Toast.LENGTH_SHORT).show()
        }
    }

    private fun changeEmail() {
        if (parentFragmentManager.backStackEntryCount > 0) {
            parentFragmentManager.popBackStack()
        } else {
            activity?.onBackPressedDispatcher?.onBackPressed()
        }
    }

    private fun handleResendState(state: SignupUiState) {
        when (state) {
            is SignupUiState.Success -> {
                viewModel.resetState()
                viewModel.isResending = false
                hideDialogProgress()
                Toast.makeText(
                    context,
                    getString(R.string.confirmation_resend_email_success, state.email),
                    Toast.LENGTH_LONG,
                ).show()
                resendCooldown.start()
            }
            is SignupUiState.Error -> {
                viewModel.resetState()
                viewModel.isResending = false
                hideDialogProgress()
                if (!resendCooldown.isActive()) {
                    isResendEnabled = true
                }
                Toast.makeText(
                    context,
                    getString(R.string.dialog_message_signup_error),
                    Toast.LENGTH_LONG,
                ).show()
            }
            is SignupUiState.Waiting -> Unit
        }
    }

    private fun showProgressDialog(label: String) {
        SimplenoteProgressDialogFragment.show(
            fragmentManager = parentFragmentManager,
            message = label,
            style = DialogFragment.STYLE_NO_TITLE,
            theme = R.style.Simperium,
            skipIfShowing = true,
        )
    }

    private fun hideDialogProgress() {
        SimplenoteProgressDialogFragment.dismiss(parentFragmentManager)
    }

    companion object {
        private const val CONFIRMATION_EMAIL_KEY = "CONFIRMATION_EMAIL_KEY"
        private const val IS_SIGNUP_KEY = "IS_SIGNUP_KEY"

        @JvmStatic
        fun newInstance(email: String?, isSignUp: Boolean): ConfirmationFragment {
            val confirmationFragment = ConfirmationFragment()
            val bundle = Bundle()
            bundle.putString(CONFIRMATION_EMAIL_KEY, email)
            bundle.putBoolean(IS_SIGNUP_KEY, isSignUp)
            confirmationFragment.arguments = bundle
            return confirmationFragment
        }
    }
}
