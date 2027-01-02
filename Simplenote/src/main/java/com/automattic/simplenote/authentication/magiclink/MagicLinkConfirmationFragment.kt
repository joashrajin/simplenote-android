package com.automattic.simplenote.authentication.magiclink

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.authentication.SignInFragment
import com.automattic.simplenote.authentication.authComposeView
import com.automattic.simplenote.compose.CodeScreen
import com.automattic.simplenote.repositories.AccountRepository
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.ResendCooldownController
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.automattic.simplenote.viewmodels.CompleteMagicLinkViewModel
import com.automattic.simplenote.viewmodels.MagicLinkRequestUiState
import com.automattic.simplenote.viewmodels.MagicLinkUiState
import com.automattic.simplenote.viewmodels.RequestMagicLinkViewModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MagicLinkConfirmationFragment : Fragment() {

    @Inject lateinit var accountRepository: AccountRepository

    private val codeState = TextFieldState()
    private var codeError by mutableStateOf<String?>(null)
    private var isResendEnabled by mutableStateOf(true)
    private var resendSecondsLeft by mutableStateOf<Int?>(null)
    private val resendCooldown = ResendCooldownController(
        onSecondsLeft = {
            isResendEnabled = false
            resendSecondsLeft = it
        },
        onFinished = {
            isResendEnabled = true
            resendSecondsLeft = null
        },
    )

    private val completeMagicLinkViewModel: CompleteMagicLinkViewModel by viewModels()
    private val requestMagicLinkViewModel: RequestMagicLinkViewModel by viewModels()

    companion object {
        const val PARAM_USERNAME = "param_username"
        private const val STATE_CODE = "state_code"
        private const val STATE_CODE_SELECTION = "state_code_selection"

        fun newInstance(username: String): Fragment {
            val magicLinkFragment = MagicLinkConfirmationFragment()
            val bundle = Bundle()
            bundle.putString(PARAM_USERNAME, username)
            magicLinkFragment.arguments = bundle
            return magicLinkFragment
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(STATE_CODE)?.let { code ->
            val (start, end) = savedInstanceState.getIntArray(STATE_CODE_SELECTION) ?: intArrayOf(0, 0)
            codeState.edit {
                replace(0, length, code)
                selection = TextRange(start, end)
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        codeError = null
        isResendEnabled = true
        resendSecondsLeft = null
        resendCooldown.restoreState(savedInstanceState)
        resendCooldown.resumeIfActive()
        completeMagicLinkViewModel.magicLinkUiState.observe(viewLifecycleOwner, ::handleState)
        requestMagicLinkViewModel.magicLinkRequestUiState.observe(viewLifecycleOwner, ::handleResendState)
        val username = arguments?.getString(PARAM_USERNAME)
        return authComposeView(inflater) {
            CodeScreen(
                email = username.orEmpty(),
                code = codeState,
                error = codeError,
                isResendEnabled = isResendEnabled,
                resendSecondsLeft = resendSecondsLeft,
                onCodeChanged = { codeError = null },
                onLogIn = ::logIn,
                onResend = ::resend,
                onLogInWithPassword = { SignInFragment.showLoginWithPassword(activity, username) },
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_CODE, codeState.text.toString())
        outState.putIntArray(STATE_CODE_SELECTION, intArrayOf(codeState.selection.start, codeState.selection.end))
        resendCooldown.saveState(outState)
    }

    override fun onDestroyView() {
        resendCooldown.cancel()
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
                if (AccountStreams.logInWithToken(accountRepository, state.email, state.token)) {
                    LoginLinkRequests.clear(requireContext())
                    activity?.finish()
                } else {
                    Toast.makeText(context, R.string.magic_link_general_error, Toast.LENGTH_LONG).show()
                }
            }
            is MagicLinkUiState.Error -> {
                completeMagicLinkViewModel.resetState()
                hideDialogProgress()
                if (state.authError == MagicLinkAuthError.INVALID_CODE) {
                    codeError = getString(state.messageRes)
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
                isResendEnabled = false
                showProgressDialog(getString(state.messageRes))
            }
            is MagicLinkRequestUiState.Success -> {
                requestMagicLinkViewModel.resetState()
                hideDialogProgress()
                codeError = null
                Toast.makeText(context, getString(R.string.magic_link_resend_code_success), Toast.LENGTH_LONG).show()
                resendCooldown.start()
            }
            is MagicLinkRequestUiState.Error -> {
                requestMagicLinkViewModel.resetState()
                hideDialogProgress()
                if (!resendCooldown.isActive()) {
                    isResendEnabled = true
                }
                Toast.makeText(context, getString(state.messageRes), Toast.LENGTH_LONG).show()
            }
            MagicLinkRequestUiState.Waiting -> Unit
        }
    }

    private fun logIn(code: String) {
        val username = arguments?.getString(PARAM_USERNAME)
        if (code.isBlank() || username.isNullOrBlank()) {
            return
        }
        if (NetworkUtils.isNetworkAvailable(requireContext())) {
            codeError = null
            completeMagicLinkViewModel.completeLogin(username, code, true)
        } else {
            showNetworkNeeded()
        }
    }

    private fun resend() {
        val username = arguments?.getString(PARAM_USERNAME)
        if (resendCooldown.isActive() || username.isNullOrBlank()) {
            return
        }
        if (NetworkUtils.isNetworkAvailable(requireContext())) {
            LoginLinkRequests.record(requireContext(), username)
            requestMagicLinkViewModel.requestLogin(username)
        } else {
            showNetworkNeeded()
        }
    }

    private fun showNetworkNeeded() {
        Toast.makeText(context, getString(R.string.simperium_dialog_message_network), Toast.LENGTH_SHORT).show()
    }

    private fun showProgressDialog(label: String) {
        SimplenoteProgressDialogFragment.show(
            fragmentManager = parentFragmentManager,
            message = label,
            style = DialogFragment.STYLE_NO_TITLE,
            theme = R.style.Simperium,
            skipIfShowing = true
        )
    }

    private fun hideDialogProgress() {
        SimplenoteProgressDialogFragment.dismiss(parentFragmentManager)
    }
}
