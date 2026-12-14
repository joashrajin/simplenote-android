package com.automattic.simplenote.authentication

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.text.Editable
import android.text.Html
import android.text.TextWatcher
import android.util.Patterns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import com.simperium.util.Logger
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

class SignupFragment : Fragment() {
    private var progressDialogFragment: SimplenoteProgressDialogFragment? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val view = inflater.inflate(R.layout.fragment_signup, container, false)
        initUi(view)
        return view
    }

    private fun initUi(view: View) {
        initFooter(view.findViewById<TextView>(com.simperium.R.id.text_footer))
        initSignupButton(view)
    }

    private fun initSignupButton(view: View) {
        val emailEditText = view.findViewById<TextInputLayout>(R.id.input_email).editText!!
        val signupButton = view.findViewById<Button>(R.id.button)
        setButtonState(signupButton, emailEditText.text)
        listenToEmailChanges(emailEditText, signupButton)
        listenToSignupClick(signupButton, emailEditText)
    }

    private fun listenToEmailChanges(emailEditText: EditText, signupButton: Button) {
        emailEditText.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                setButtonState(signupButton, s)
            }

            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
        })
    }

    private fun listenToSignupClick(signupButton: Button, emailEditText: EditText) {
        signupButton.setOnClickListener {
            if (NetworkUtils.isNetworkAvailable(requireContext())) {
                showProgressDialog()
                val email = emailEditText.text.toString()
                LoginLinkRequests.record(requireContext(), email)
                signupUser(email)
            } else {
                showDialogError(getString(R.string.simperium_dialog_message_network))
            }
        }
    }

    private fun showProgressDialog() {
        val fragment = SimplenoteProgressDialogFragment.newInstance(
            getString(R.string.simperium_dialog_progress_signing_up)
        )
        progressDialogFragment = fragment
        fragment.setStyle(DialogFragment.STYLE_NO_TITLE, R.style.Simperium)
        fragment.show(requireFragmentManager(), SimplenoteProgressDialogFragment.TAG)
    }

    private fun hideDialogProgress() {
        val fragment = progressDialogFragment ?: return
        if (!fragment.isHidden) {
            fragment.dismiss()
            progressDialogFragment = null
        }
    }

    private fun signupUser(email: String) {
        OkHttpClient()
            .newBuilder()
            .readTimeout(TIMEOUT_SECS.toLong(), TimeUnit.SECONDS)
            .build()
            .newCall(buildCall(email))
            .enqueue(buildCallback(email))
    }

    private fun buildCall(email: String): Request {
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

    private fun buildCallback(email: String): Callback {
        return object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                val activity = activity ?: return
                activity.runOnUiThread {
                    showDialogError(getString(R.string.dialog_message_signup_error))
                    AppLog.add(AppLog.Type.ACCOUNT, "Sign up failure: ${e.message}")
                    Logger.log(e.message, e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val activity = activity ?: return
                    activity.runOnUiThread {
                        hideDialogProgress()
                        DisplayUtils.hideKeyboard(view)
                        showConfirmationScreen(email)
                    }
                }
            }
        }
    }

    private fun showDialogError(message: String) {
        hideDialogProgress()
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.simperium_dialog_title_error)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showConfirmationScreen(email: String) {
        val confirmationFragment = ConfirmationFragment.newInstance(email, true)
        requireFragmentManager().beginTransaction()
            .replace(R.id.fragment_container, confirmationFragment, SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG)
            .commit()
    }

    private fun setButtonState(signupButton: Button, email: CharSequence) {
        signupButton.isEnabled = isValidEmail(email)
    }

    private fun isValidEmail(text: CharSequence): Boolean {
        return Patterns.EMAIL_ADDRESS.matcher(text).matches()
    }

    private fun initFooter(footer: TextView) {
        val colorLink = Integer.toHexString(
            ContextCompat.getColor(requireActivity(), com.simperium.R.color.text_link) and 0xffffff
        )
        footer.text = Html.fromHtml(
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
            if (BrowserUtils.isBrowserInstalled(requireContext())) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } else {
                BrowserUtils.showDialogErrorBrowser(requireContext(), url)
            }
        }
    }

    companion object {
        private const val TIMEOUT_SECS = 30
        private const val HTTP_SCHEME = "https"
        private const val HTTP_HOST = "app.simplenote.com"
        private const val SIMPLENOTE_SIGNUP_PATH = "account/request-signup"
        private const val ACCEPT_LANGUAGE = "Accept-Language"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaTypeOrNull()
    }
}
