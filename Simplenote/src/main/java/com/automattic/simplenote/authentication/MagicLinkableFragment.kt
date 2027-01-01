package com.automattic.simplenote.authentication

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextRange
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.automattic.simplenote.R
import com.automattic.simplenote.authentication.magiclink.MagicLinkConfirmationFragment
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** The view of a screen on the way to an account, in the app's theme. */
internal fun authComposeView(inflater: LayoutInflater, content: @Composable () -> Unit): View =
    ComposeView(inflater.context).apply {
        // The id keeps what the composition saves through rotation and process death.
        id = R.id.auth_content
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent { SimplenoteTheme(content) }
    }

/**
 * Base class used to share logic between sign up and login, specifically related to magic links.
 */
abstract class MagicLinkableFragment : Fragment() {

    /** The email field's text and cursor. The fragment keeps them, so they are there before the screen is drawn. */
    protected val emailState = TextFieldState()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(STATE_EMAIL)?.let { email ->
            val (start, end) = savedInstanceState.getIntArray(STATE_EMAIL_SELECTION) ?: intArrayOf(0, 0)
            emailState.edit {
                replace(0, length, email)
                selection = TextRange(start, end)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_EMAIL, emailState.text.toString())
        outState.putIntArray(STATE_EMAIL_SELECTION, intArrayOf(emailState.selection.start, emailState.selection.end))
        super.onSaveInstanceState(outState)
    }

    protected fun showConfirmationScreen(email: String, isSignUp: Boolean) {
        // Closes the keyboard, and Back then returns without focus, as it did before. Up to Android 8.1, clearing
        // focus hands it straight back unless nothing in this screen can take it.
        (view as? ViewGroup)?.run {
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            clearFocus()
        }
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

    private companion object {
        private const val STATE_EMAIL = "STATE_EMAIL"
        private const val STATE_EMAIL_SELECTION = "STATE_EMAIL_SELECTION"
    }
}
