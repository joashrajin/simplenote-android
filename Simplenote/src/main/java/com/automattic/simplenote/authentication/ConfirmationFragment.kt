package com.automattic.simplenote.authentication

import android.os.Bundle
import android.os.CountDownTimer
import android.os.SystemClock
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
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.SignupUiState
import com.automattic.simplenote.viewmodels.SignupViewModel
import kotlin.math.ceil

class ConfirmationFragment : Fragment() {
    private val viewModel: SignupViewModel by viewModels()

    private var isResendEnabled by mutableStateOf(true)
    private var resendSecondsLeft by mutableStateOf<Int?>(null)
    private var resendCooldownTimer: CountDownTimer? = null
    private var cooldownEndElapsedRealtime: Long = 0L

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        isResendEnabled = !viewModel.isResending
        resendSecondsLeft = null
        cooldownEndElapsedRealtime = savedInstanceState?.getLong(STATE_COOLDOWN_END_ELAPSED, 0L) ?: 0L
        val remainingCooldownMs = cooldownEndElapsedRealtime - SystemClock.elapsedRealtime()
        if (remainingCooldownMs > 0L) {
            startResendCooldown(remainingCooldownMs)
        }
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
        outState.putLong(STATE_COOLDOWN_END_ELAPSED, cooldownEndElapsedRealtime)
    }

    override fun onDestroyView() {
        resendCooldownTimer?.cancel()
        resendCooldownTimer = null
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
        if (viewModel.isResending || isCooldownActive()) {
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
                startResendCooldown(RESEND_COOLDOWN_MS)
            }
            is SignupUiState.Error -> {
                viewModel.resetState()
                viewModel.isResending = false
                hideDialogProgress()
                if (!isCooldownActive()) {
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

    private fun isCooldownActive(): Boolean = cooldownEndElapsedRealtime > SystemClock.elapsedRealtime()

    private fun startResendCooldown(durationMs: Long) {
        resendCooldownTimer?.cancel()
        cooldownEndElapsedRealtime = SystemClock.elapsedRealtime() + durationMs
        isResendEnabled = false
        updateSecondsLeft(durationMs)
        resendCooldownTimer = object : CountDownTimer(durationMs, COUNTDOWN_INTERVAL_MS) {
            override fun onTick(millisUntilFinished: Long) {
                updateSecondsLeft(millisUntilFinished)
            }

            override fun onFinish() {
                cooldownEndElapsedRealtime = 0L
                resendCooldownTimer = null
                isResendEnabled = !viewModel.isResending
                resendSecondsLeft = null
            }
        }.start()
    }

    private fun updateSecondsLeft(millisRemaining: Long) {
        resendSecondsLeft = ceil(millisRemaining / 1_000.0).toInt().coerceAtLeast(1)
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
        private const val STATE_COOLDOWN_END_ELAPSED = "state_cooldown_end_elapsed"
        internal const val RESEND_COOLDOWN_MS = 60_000L
        private const val COUNTDOWN_INTERVAL_MS = 1_000L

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
