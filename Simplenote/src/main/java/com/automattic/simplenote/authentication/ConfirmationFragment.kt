package com.automattic.simplenote.authentication

import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.text.HtmlCompat
import androidx.core.text.htmlEncode
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.ResendCooldownController
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.SignupUiState
import com.automattic.simplenote.viewmodels.SignupViewModel

class ConfirmationFragment : Fragment() {
    private val viewModel: SignupViewModel by viewModels()

    private var resendEmailButton: Button? = null
    private var changeEmailButton: Button? = null
    private val resendCooldownController = ResendCooldownController(
        defaultLabelRes = R.string.confirmation_resend_email,
        cooldownLabelRes = R.string.confirmation_resend_email_cooldown,
        buttonProvider = { resendEmailButton },
        onFinished = { button ->
            button?.isEnabled = !viewModel.isResending
            button?.setText(R.string.confirmation_resend_email)
        },
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val view = inflater.inflate(R.layout.fragment_confirmation, container, false)
        resendCooldownController.restoreState(savedInstanceState)
        initUi(view)
        viewModel.signupUiState.observe(viewLifecycleOwner, ::handleResendState)
        return view
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        resendCooldownController.saveState(outState)
    }

    override fun onDestroyView() {
        resendCooldownController.cancel()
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
        val emailConfirmationText = HtmlCompat.fromHtml(
            String.format(getString(stringRes), boldEmail),
            HtmlCompat.FROM_HTML_MODE_LEGACY
        )
        emailConfirmation.text = emailConfirmationText
    }

    private fun initActions(view: View) {
        resendEmailButton = view.findViewById(R.id.resend_email_button)
        changeEmailButton = view.findViewById(R.id.change_email_button)

        if (viewModel.isResending) {
            resendEmailButton?.isEnabled = false
        }

        resendEmailButton?.setOnClickListener {
            if (viewModel.isResending || resendCooldownController.isActive()) {
                return@setOnClickListener
            }
            val email = arguments?.getString(CONFIRMATION_EMAIL_KEY)
            if (email.isNullOrBlank()) {
                return@setOnClickListener
            }
            if (NetworkUtils.isNetworkAvailable(view.context)) {
                viewModel.isResending = true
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

        resendCooldownController.resumeIfActive()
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
                resendCooldownController.start()
            }
            is SignupUiState.Error -> {
                viewModel.resetState()
                viewModel.isResending = false
                hideDialogProgress()
                if (!resendCooldownController.isActive()) {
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

    private fun initSupport(support: TextView) {
        val supportEmail = getString(R.string.support_email)
        val link = "<a href='mailto:$supportEmail'>$supportEmail</a>"
        val supportText = HtmlCompat.fromHtml(
            String.format(getString(R.string.support_text), link),
            HtmlCompat.FROM_HTML_MODE_LEGACY
        )
        support.text = supportText
        support.movementMethod = LinkMovementMethod.getInstance()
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
