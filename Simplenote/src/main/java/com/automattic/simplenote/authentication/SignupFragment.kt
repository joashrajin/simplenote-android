package com.automattic.simplenote.authentication

import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.viewModels
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.HtmlCompat
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.viewmodels.SignupUiState
import com.automattic.simplenote.viewmodels.SignupViewModel
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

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
            val email = emailEditText.text.toString()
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
        viewModel.signup(email, buildSignupRequest(email))
    }

    private fun buildJsonBody(email: String): RequestBody = Companion.buildJsonBody(email)

    private fun buildUrl(): HttpUrl = Companion.buildUrl()

    private fun getLanguage(): String = Companion.getLanguage()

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
            )
        )
        footer.setOnClickListener {
            val url = getString(com.simperium.R.string.simperium_footer_signup_url)
            BrowserUtils.launchBrowserOrShowError(requireContext(), url)
        }
    }

    companion object {
        private const val HTTP_SCHEME = "https"
        private const val HTTP_HOST = "app.simplenote.com"
        private const val SIMPLENOTE_SIGNUP_PATH = "account/request-signup"
        private const val ACCEPT_LANGUAGE = "Accept-Language"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaTypeOrNull()

        internal fun buildSignupRequest(email: String): Request {
            return Request.Builder()
                .url(buildUrl())
                .post(buildJsonBody(email))
                .header(ACCEPT_LANGUAGE, getLanguage())
                .build()
        }

        private fun buildJsonBody(email: String): RequestBody {
            val json = JSONObject()
            try {
                json.put("username", email)
            } catch (e: JSONException) {
                throw IllegalArgumentException("Cannot construct json with supplied email: $email")
            }
            return json.toString().toRequestBody(JSON_MEDIA_TYPE)
        }

        private fun buildUrl(): HttpUrl {
            return HttpUrl.Builder()
                .scheme(HTTP_SCHEME)
                .host(HTTP_HOST)
                .addPathSegments(SIMPLENOTE_SIGNUP_PATH)
                .build()
        }

        private fun getLanguage(): String {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                LocaleList.getDefault().toLanguageTags()
            } else {
                Locale.getDefault().language
            }
        }
    }
}
