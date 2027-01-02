package com.automattic.simplenote.authentication

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Patterns
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.automattic.simplenote.R
import com.automattic.simplenote.authentication.magiclink.MagicLinkConfirmationFragment
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout

/**
 * Base class used to share logic between sign up and login, specifically related to magic links.
 */
abstract class MagicLinkableFragment : Fragment() {

    private var emailInputLayout: TextInputLayout? = null
    private var emailField: EditText? = null

    abstract fun inflateLayout(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View?

    abstract fun actionButtonText(): String

    abstract fun onActionButtonClicked(view: View, emailEditText: EditText)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        super.onCreateView(inflater, container, savedInstanceState)
        val view = inflateLayout(inflater, container, savedInstanceState)
        view?.let { initSignupButton(it) }
        return view
    }

    override fun onDestroyView() {
        super.onDestroyView()
        emailInputLayout = null
        emailField = null
    }

    private fun initSignupButton(view: View) {
        emailInputLayout = view.findViewById(R.id.input_email)
        emailField = emailInputLayout?.editText
        val signupButton = view.findViewById<Button>(R.id.button)
        signupButton.text = actionButtonText()

        emailField?.let {
            setButtonState(signupButton, it.text)
            listenToEmailChanges(it, signupButton)
            listenToEmailFocusChanges(it)
            listenToEmailEditorAction(it, signupButton)
            listenToActionButtonClick(signupButton, it)
        }
    }

    private fun setButtonState(signupButton: Button, email: CharSequence) {
        signupButton.isEnabled = isValidEmail(email)
    }

    private fun isValidEmail(text: CharSequence): Boolean {
        return Patterns.EMAIL_ADDRESS.matcher(text.trim()).matches()
    }

    private fun listenToEmailChanges(emailEditText: EditText, signupButton: Button) {
        emailEditText.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                emailInputLayout?.error = null
                setButtonState(signupButton, s)
            }

            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
        })
    }

    private fun listenToEmailFocusChanges(emailEditText: EditText) {
        emailEditText.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                val trimmedEmail = emailEditText.text.toString().trim()
                emailInputLayout?.error = if (trimmedEmail.isNotEmpty() && !isValidEmail(trimmedEmail)) {
                    emailInputLayout?.context?.getString(R.string.simperium_error_email)
                } else {
                    null
                }
            }
        }
    }

    private fun listenToEmailEditorAction(emailEditText: EditText, actionButton: Button) {
        emailEditText.setOnEditorActionListener { _, actionId, event ->
            val isSubmitAction = actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEND ||
                (
                    actionId == EditorInfo.IME_NULL &&
                        event?.action == KeyEvent.ACTION_DOWN &&
                        event.keyCode == KeyEvent.KEYCODE_ENTER
                    )
            if (!isSubmitAction) {
                return@setOnEditorActionListener false
            }
            val trimmedEmail = emailEditText.text.toString().trim()
            if (isValidEmail(trimmedEmail)) {
                emailInputLayout?.error = null
                onActionButtonClicked(actionButton, emailEditText)
            } else if (trimmedEmail.isNotEmpty()) {
                emailInputLayout?.error = emailInputLayout?.context?.getString(R.string.simperium_error_email)
            }
            true
        }
    }

    private fun listenToActionButtonClick(actionButton: Button, emailEditText: EditText) {
        actionButton.setOnClickListener {
            onActionButtonClicked(it, emailEditText)
        }
    }

    protected fun showConfirmationScreen(email: String, isSignUp: Boolean) {
        if (isSignUp) {
            val confirmationFragment = ConfirmationFragment.newInstance(email, isSignUp)
            parentFragmentManager.beginTransaction()
                .replace(R.id.fragment_container, confirmationFragment, SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG)
                .addToBackStack(null)
                .commit()
        } else {
            val magicLinkConfirmationFrag = MagicLinkConfirmationFragment.newInstance(email)
            parentFragmentManager.beginTransaction()
                .replace(
                    R.id.fragment_container,
                    magicLinkConfirmationFrag,
                    SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG
                )
                .addToBackStack(null)
                .commit()
        }
    }

    fun showProgressDialog(label: String) {
        SimplenoteProgressDialogFragment.show(
            fragmentManager = parentFragmentManager,
            message = label,
            style = DialogFragment.STYLE_NO_TITLE,
            theme = R.style.Simperium,
            skipIfShowing = true
        )
    }

    protected fun hideDialogProgress() {
        SimplenoteProgressDialogFragment.dismiss(parentFragmentManager)
    }

    protected fun showDialogError(message: String) {
        hideDialogProgress()
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.simperium_dialog_title_error)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /**
     * Exposes the field used to store the email
     */
    protected fun getEmailEditText() = emailField
}
