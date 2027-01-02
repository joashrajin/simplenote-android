package com.automattic.simplenote.authentication

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.text.HtmlCompat
import androidx.fragment.app.viewModels
import com.automattic.simplenote.R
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

    override fun inflateLayout(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val view = inflater.inflate(R.layout.fragment_signup, container, false)
        initFooter(view.findViewById(com.simperium.R.id.text_footer))
        return view
    }

    override fun actionButtonText(): String = getString(R.string.simperium_button_signup)

    override fun onActionButtonClicked(view: View, emailEditText: EditText) {
        if (NetworkUtils.isNetworkAvailable(requireContext())) {
            showProgressDialog(getString(R.string.simperium_dialog_progress_signing_up))
            val email = emailEditText.text.toString().trim()
            LoginLinkRequests.record(requireContext(), email)
            signupUser(email)
        } else {
            showDialogError(getString(R.string.simperium_dialog_message_network))
        }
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
        val normalizedEmail = email.trim()
        viewModel.signup(normalizedEmail, buildCall(normalizedEmail))
    }

    internal fun buildCall(email: String): Request = buildSignupRequest(email)

    private fun initFooter(footer: TextView) {
        val colorLink = Integer.toHexString(
            ContextCompat.getColor(requireActivity(), com.simperium.R.color.text_link) and 0xffffff
        )
        footer.text = HtmlCompat.fromHtml(
            String.format(
                resources.getString(com.simperium.R.string.simperium_footer_signup),
                "<span style=\"color:#",
                colorLink,
                "\">",
                "</span>"
            ),
            HtmlCompat.FROM_HTML_MODE_LEGACY
        )
        footer.setOnClickListener {
            val url = getString(com.simperium.R.string.simperium_footer_signup_url)
            BrowserUtils.launchBrowserOrShowError(requireContext(), url)
        }
    }

    companion object {
        private const val SIMPLENOTE_SIGNUP_PATH = "account/request-signup"

        internal fun buildSignupRequest(email: String): Request {
            val normalizedEmail = email.trim()
            val body = AccountNetworkUtils.buildJsonRequestBody(
                mapOf("username" to normalizedEmail)
            ) {
                "Cannot construct json with supplied email: $normalizedEmail"
            }
            return AccountNetworkUtils.buildPostRequest(SIMPLENOTE_SIGNUP_PATH, body)
        }
    }
}
