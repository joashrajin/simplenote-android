package com.automattic.simplenote.authentication

import android.os.Bundle
import android.os.CountDownTimer
import android.os.SystemClock
import android.text.method.LinkMovementMethod
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.text.htmlEncode
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.HtmlCompat
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.SignupUiState
import com.automattic.simplenote.viewmodels.SignupViewModel
import kotlin.math.ceil

class ConfirmationFragment : Fragment() {
    private val viewModel: SignupViewModel by viewModels()

    private var progressDialogFragment: SimplenoteProgressDialogFragment? = null
    private var resendEmailButton: Button? = null
    private var changeEmailButton: Button? = null
    private var resendCooldownTimer: CountDownTimer? = null
    private var cooldownEndElapsedRealtime: Long = 0L
    private var isResending: Boolean = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val view = inflater.inflate(R.layout.fragment_confirmation, container, false)
        cooldownEndElapsedRealtime = savedInstanceState?.getLong(STATE_COOLDOWN_END_ELAPSED, 0L) ?: 0L
        isResending = savedInstanceState?.getBoolean(STATE_IS_RESENDING, false) ?: false
        initUi(view)
        viewModel.signupUiState.observe(viewLifecycleOwner, ::handleResendState)
        return view
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(STATE_COOLDOWN_END_ELAPSED, cooldownEndElapsedRealtime)
        outState.putBoolean(STATE_IS_RESENDING, isResending)
    }

    override fun onDestroyView() {
        resendCooldownTimer?.cancel()
        resendCooldownTimer = null
        resendEmailButton = null
        changeEmailButton = null
        super.onDestroyView()
    }

    private fun initUi(view: View) {
        initEmailConfirmation(view.findViewById(R.id.email_confirmation_text)!!)
        initActions(view)
        initSupport(view.findViewById(R.id.support_text)!!)
    }

    private fun initEmailConfirmation(emailConfirmation: TextView) {
        val args = arguments
        val isSignup = args?.getBoolean(IS_SIGNUP_KEY, true) ?: true
        val email = args?.getString(CONFIRMATION_EMAIL_KEY).orEmpty()
        val boldEmail = "<b>" + email.htmlEncode() + "</b>"
        @StringRes val stringRes = if (isSignup) {
            R.string.email_confirmation_text
        } else {
            R.string.magic_link_request_login_dialog
        }
        val emailConfirmationText = HtmlCompat.fromHtml(String.format(getString(stringRes), boldEmail))
        emailConfirmation.text = emailConfirmationText
    }

    private fun initActions(view: View) {
        resendEmailButton = view.findViewById(R.id.resend_email_button)
        changeEmailButton = view.findViewById(R.id.change_email_button)

        if (isResending) {
            resendEmailButton?.isEnabled = false
        }

        resendEmailButton?.setOnClickListener {
            if (isResending || isCooldownActive()) {
                return@setOnClickListener
            }
            val email = arguments?.getString(CONFIRMATION_EMAIL_KEY)
            if (email.isNullOrBlank()) {
                return@setOnClickListener
            }
            if (NetworkUtils.isNetworkAvailable(view.context)) {
                isResending = true
                resendEmailButton?.isEnabled = false
                showProgressDialog(getString(R.string.simperium_dialog_progress_signing_up))
                LoginLinkRequests.record(requireContext(), email)
                viewModel.signup(email, SignupFragment.buildSignupRequest(email))
            } else {
                Toast.makeText(
                    view.context,
                    getString(R.string.simperium_dialog_message_network),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        changeEmailButton?.setOnClickListener {
            if (parentFragmentManager.backStackEntryCount > 0) {
                parentFragmentManager.popBackStack()
            } else {
                activity?.onBackPressedDispatcher?.onBackPressed()
            }
        }

        val remainingCooldownMs = cooldownEndElapsedRealtime - SystemClock.elapsedRealtime()
        if (remainingCooldownMs > 0L) {
            startResendCooldown(remainingCooldownMs)
        }
    }

    private fun handleResendState(state: SignupUiState) {
        when (state) {
            is SignupUiState.Success -> {
                viewModel.resetState()
                isResending = false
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
                isResending = false
                hideDialogProgress()
                if (!isCooldownActive()) {
                    resendEmailButton?.isEnabled = true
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
        resendEmailButton?.isEnabled = false
        updateCooldownButtonLabel(durationMs)
        resendCooldownTimer = object : CountDownTimer(durationMs, COUNTDOWN_INTERVAL_MS) {
            override fun onTick(millisUntilFinished: Long) {
                updateCooldownButtonLabel(millisUntilFinished)
            }

            override fun onFinish() {
                cooldownEndElapsedRealtime = 0L
                resendCooldownTimer = null
                resendEmailButton?.isEnabled = !isResending
                resendEmailButton?.setText(R.string.confirmation_resend_email)
            }
        }.start()
    }

    private fun updateCooldownButtonLabel(millisRemaining: Long) {
        val secondsRemaining = ceil(millisRemaining / 1_000.0).toInt().coerceAtLeast(1)
        resendEmailButton?.text = getString(R.string.confirmation_resend_email_cooldown, secondsRemaining)
    }

    private fun showProgressDialog(label: String) {
        findProgressDialog()?.let {
            progressDialogFragment = it
            return
        }

        progressDialogFragment = SimplenoteProgressDialogFragment.newInstance(label)
        progressDialogFragment?.setStyle(DialogFragment.STYLE_NO_TITLE, R.style.Simperium)
        progressDialogFragment?.show(parentFragmentManager, SimplenoteProgressDialogFragment.TAG)
    }

    private fun hideDialogProgress() {
        findProgressDialog()?.let {
            if (!it.isHidden) {
                it.dismiss()
            }
        }
        progressDialogFragment = null
    }

    private fun findProgressDialog(): SimplenoteProgressDialogFragment? =
        progressDialogFragment
            ?: parentFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG)
                as? SimplenoteProgressDialogFragment

    private fun initSupport(support: TextView) {
        val supportEmail = getString(R.string.support_email)
        val link = "<a href='mailto:$supportEmail'>$supportEmail</a>"
        val supportText = HtmlCompat.fromHtml(String.format(getString(R.string.support_text), link))
        support.text = supportText
        support.movementMethod = LinkMovementMethod.getInstance()
    }

    companion object {
        private const val CONFIRMATION_EMAIL_KEY = "CONFIRMATION_EMAIL_KEY"
        private const val IS_SIGNUP_KEY = "IS_SIGNUP_KEY"
        private const val STATE_COOLDOWN_END_ELAPSED = "state_cooldown_end_elapsed"
        private const val STATE_IS_RESENDING = "state_is_resending"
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
