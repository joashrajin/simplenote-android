package com.automattic.simplenote.authentication.magiclink

import android.os.Bundle
import android.os.CountDownTimer
import android.os.SystemClock
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.core.text.HtmlCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.authentication.SignInFragment
import com.automattic.simplenote.repositories.AccountRepository
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.CompleteMagicLinkViewModel
import com.automattic.simplenote.viewmodels.MagicLinkRequestUiState
import com.automattic.simplenote.viewmodels.MagicLinkUiState
import com.automattic.simplenote.viewmodels.RequestMagicLinkViewModel
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.ceil

@AndroidEntryPoint
class MagicLinkConfirmationFragment : Fragment() {

    @Inject lateinit var accountRepository: AccountRepository

    private var progressDialogFragment: SimplenoteProgressDialogFragment? = null

    private var codeInputLayout: TextInputLayout? = null
    private var codeEditText: EditText? = null
    private var actionCodeButton: Button? = null
    private var resendCodeButton: Button? = null
    private var loginWithPassword: TextView? = null
    private var resendCooldownTimer: CountDownTimer? = null
    private var cooldownEndElapsedRealtime: Long = 0L

    private val completeMagicLinkViewModel: CompleteMagicLinkViewModel by viewModels()
    private val requestMagicLinkViewModel: RequestMagicLinkViewModel by viewModels()

    companion object {
        const val PARAM_USERNAME = "param_username"
        private const val STATE_COOLDOWN_END_ELAPSED = "state_cooldown_end_elapsed"
        internal const val RESEND_COOLDOWN_MS = 60_000L
        private const val COUNTDOWN_INTERVAL_MS = 1_000L

        fun newInstance(username: String): Fragment {
            val magicLinkFragment = MagicLinkConfirmationFragment()
            val bundle = Bundle()
            bundle.putString(PARAM_USERNAME, username)
            magicLinkFragment.arguments = bundle
            return magicLinkFragment
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val view = inflater.inflate(R.layout.fragment_magic_link_code, container, false)
        cooldownEndElapsedRealtime = savedInstanceState?.getLong(STATE_COOLDOWN_END_ELAPSED, 0L) ?: 0L
        initUi(view)
        completeMagicLinkViewModel.magicLinkUiState.observe(viewLifecycleOwner, ::handleState)
        requestMagicLinkViewModel.magicLinkRequestUiState.observe(viewLifecycleOwner, ::handleResendState)
        return view
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(STATE_COOLDOWN_END_ELAPSED, cooldownEndElapsedRealtime)
    }

    override fun onDestroyView() {
        resendCooldownTimer?.cancel()
        resendCooldownTimer = null
        codeInputLayout = null
        codeEditText = null
        actionCodeButton = null
        resendCodeButton = null
        loginWithPassword = null
        super.onDestroyView()
    }

    private fun handleState(state: MagicLinkUiState) {
        when (state) {
            is MagicLinkUiState.Loading -> {
                showProgressDialog(getString(state.messageRes))
            }
            is MagicLinkUiState.Success -> {
                completeMagicLinkViewModel.resetState()
                hideDialogProgress()
                LoginLinkRequests.clear(requireContext())
                AccountStreams.logInWithToken(accountRepository, state.email, state.token)
                activity?.finish()
            }
            is MagicLinkUiState.Error -> {
                completeMagicLinkViewModel.resetState()
                hideDialogProgress()
                if (state.authError == MagicLinkAuthError.INVALID_CODE) {
                    codeInputLayout?.error = getString(state.messageRes)
                } else {
                    Toast.makeText(context, getString(state.messageRes), Toast.LENGTH_LONG).show()
                }
            }
            MagicLinkUiState.Waiting -> {
                if (requestMagicLinkViewModel.magicLinkRequestUiState.value !is MagicLinkRequestUiState.Loading) {
                    hideDialogProgress()
                }
            }
        }
    }

    private fun handleResendState(state: MagicLinkRequestUiState) {
        when (state) {
            is MagicLinkRequestUiState.Loading -> {
                resendCodeButton?.isEnabled = false
                showProgressDialog(getString(state.messageRes))
            }
            is MagicLinkRequestUiState.Success -> {
                requestMagicLinkViewModel.resetState()
                hideDialogProgress()
                codeInputLayout?.error = null
                Toast.makeText(context, getString(R.string.magic_link_resend_code_success), Toast.LENGTH_LONG).show()
                startResendCooldown(RESEND_COOLDOWN_MS)
            }
            is MagicLinkRequestUiState.Error -> {
                requestMagicLinkViewModel.resetState()
                hideDialogProgress()
                if (!isCooldownActive()) {
                    resendCodeButton?.isEnabled = true
                }
                Toast.makeText(context, getString(state.messageRes), Toast.LENGTH_LONG).show()
            }
            MagicLinkRequestUiState.Waiting -> Unit
        }
    }

    private fun initUi(view: View) {
        val textView: TextView = view.findViewById(R.id.magic_link_enter_code_message)
        arguments?.getString(PARAM_USERNAME)?.let {
            val bolded = "<br/><b>$it</b>"
            textView.text = HtmlCompat.fromHtml(
                String.format(
                    getString(R.string.magic_link_confirm_code_message),
                    bolded
                ),
                HtmlCompat.FROM_HTML_MODE_LEGACY
            )
        }
        codeInputLayout = view.findViewById(R.id.confirmation_code_input_layout)
        codeEditText = view.findViewById(R.id.confirmation_code_textfield)
        actionCodeButton = view.findViewById(R.id.confirmation_code_button)
        resendCodeButton = view.findViewById(R.id.resend_code_button)

        actionCodeButton?.isEnabled = false
        actionCodeButton?.setOnClickListener {
            val code = codeEditText?.text?.toString()
            val username = arguments?.getString(PARAM_USERNAME)
            if (!code.isNullOrBlank() && !username.isNullOrBlank()) {
                if (NetworkUtils.isNetworkAvailable(view.context)) {
                    codeInputLayout?.error = null
                    completeMagicLinkViewModel.completeLogin(username, code, true)
                } else {
                    Toast.makeText(view.context, getString(R.string.simperium_dialog_message_network), Toast.LENGTH_SHORT).show()
                }
            }
        }
        // A code copied out of an email often brings a space or a line break, which the length limit would count.
        val trimSurroundingSpace = InputFilter { source, start, end, _, _, _ ->
            val added = source.subSequence(start, end)
            added.trim { it.isWhitespace() || Character.isSpaceChar(it) }.takeIf { it.length < added.length }
        }
        codeEditText?.run { filters = arrayOf(trimSurroundingSpace) + filters }
        codeEditText?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                // no-ops
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                // no-ops
            }

            override fun afterTextChanged(s: Editable?) {
                codeInputLayout?.error = null
                actionCodeButton?.isEnabled = s != null && s.length >= 6
            }
        })
        resendCodeButton?.setOnClickListener {
            if (isCooldownActive()) {
                return@setOnClickListener
            }
            val username = arguments?.getString(PARAM_USERNAME)
            if (!username.isNullOrBlank()) {
                if (NetworkUtils.isNetworkAvailable(view.context)) {
                    LoginLinkRequests.record(requireContext(), username)
                    requestMagicLinkViewModel.requestLogin(username)
                } else {
                    Toast.makeText(view.context, getString(R.string.simperium_dialog_message_network), Toast.LENGTH_SHORT).show()
                }
            }
        }
        val remainingCooldownMs = cooldownEndElapsedRealtime - SystemClock.elapsedRealtime()
        if (remainingCooldownMs > 0L) {
            startResendCooldown(remainingCooldownMs)
        }
        loginWithPassword = view.findViewById(R.id.login_with_password_button)
        loginWithPassword?.setOnClickListener { _ ->
            val username: String? = arguments?.getString(PARAM_USERNAME)
            SignInFragment.showLoginWithPassword(activity, username)
        }
    }

    private fun isCooldownActive(): Boolean = cooldownEndElapsedRealtime > SystemClock.elapsedRealtime()

    private fun startResendCooldown(durationMs: Long) {
        resendCooldownTimer?.cancel()
        cooldownEndElapsedRealtime = SystemClock.elapsedRealtime() + durationMs
        resendCodeButton?.isEnabled = false
        updateCooldownButtonLabel(durationMs)
        resendCooldownTimer = object : CountDownTimer(durationMs, COUNTDOWN_INTERVAL_MS) {
            override fun onTick(millisUntilFinished: Long) {
                updateCooldownButtonLabel(millisUntilFinished)
            }

            override fun onFinish() {
                cooldownEndElapsedRealtime = 0L
                resendCooldownTimer = null
                resendCodeButton?.isEnabled = true
                resendCodeButton?.setText(R.string.magic_link_resend_code)
            }
        }.start()
    }

    private fun updateCooldownButtonLabel(millisRemaining: Long) {
        val secondsRemaining = ceil(millisRemaining / 1_000.0).toInt().coerceAtLeast(1)
        resendCodeButton?.text = getString(R.string.magic_link_resend_code_cooldown, secondsRemaining)
    }

    private fun showProgressDialog(label: String) {
        findProgressDialog()?.let {
            progressDialogFragment = it
            return
        }

        progressDialogFragment =
            SimplenoteProgressDialogFragment.newInstance(label)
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

    // A progress dialog retained across a configuration change outlives this fragment's field.
    private fun findProgressDialog(): SimplenoteProgressDialogFragment? =
        progressDialogFragment
            ?: parentFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG)
                as? SimplenoteProgressDialogFragment
}
