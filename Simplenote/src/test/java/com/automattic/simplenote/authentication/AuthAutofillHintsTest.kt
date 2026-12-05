package com.automattic.simplenote.authentication

import android.app.Application
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import androidx.appcompat.view.ContextThemeWrapper
import com.automattic.simplenote.R
import com.google.android.material.textfield.TextInputLayout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AuthAutofillHintsTest {

    @Test
    fun loginLayoutSetsEmailAddressAutofillHint() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Style_Default)
        val layout = LayoutInflater.from(context).inflate(R.layout.fragment_login, null)
        val emailField = layout.findViewById<EditText>(R.id.email_edit_text)

        assertArrayEquals(arrayOf(View.AUTOFILL_HINT_EMAIL_ADDRESS), emailField.autofillHints)
    }

    @Test
    fun signupLayoutSetsEmailAddressAutofillHint() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Style_Default)
        val layout = LayoutInflater.from(context).inflate(R.layout.fragment_signup, null)
        val emailField = layout.findViewById<EditText>(R.id.email_edit_text)

        assertArrayEquals(arrayOf(View.AUTOFILL_HINT_EMAIL_ADDRESS), emailField.autofillHints)
    }

    @Test
    fun credentialsLayoutSetsEmailAndPasswordAutofillHints() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Style_Default)
        val layout = LayoutInflater.from(context).inflate(R.layout.new_activity_credentials, null)
        val emailField = layout.findViewById<TextInputLayout>(R.id.input_email).editText
        val passwordField = layout.findViewById<TextInputLayout>(R.id.input_password).editText

        assertNotNull(emailField)
        assertNotNull(passwordField)
        assertArrayEquals(arrayOf(View.AUTOFILL_HINT_EMAIL_ADDRESS), emailField!!.autofillHints)
        // Android 15+ appends "passwordAuto" alongside explicit hints on textPassword fields.
        val passwordHints = passwordField!!.autofillHints.orEmpty().toList()
        assertEquals(View.AUTOFILL_HINT_PASSWORD, passwordHints.firstOrNull())
    }

    @Test
    fun newCredentialsActivityUsesPasswordHintForLogin() {
        val intent = Intent(RuntimeEnvironment.getApplication(), NewCredentialsActivity::class.java)
            .putExtra("EXTRA_IS_LOGIN", true)
        val controller = Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).create()
        val activity = controller.get()
        val emailField = activity.findViewById<TextInputLayout>(R.id.input_email).editText
        val passwordField = activity.findViewById<TextInputLayout>(R.id.input_password).editText

        assertArrayEquals(arrayOf(View.AUTOFILL_HINT_EMAIL_ADDRESS), emailField!!.autofillHints)
        val passwordHints = passwordField!!.autofillHints.orEmpty().toList()
        assertEquals(View.AUTOFILL_HINT_PASSWORD, passwordHints.firstOrNull())
        assertFalse(passwordHints.contains(NewCredentialsActivity.AUTOFILL_HINT_NEW_PASSWORD))
        controller.destroy()
    }

    @Test
    fun newCredentialsActivityUsesNewPasswordHintForSignup() {
        val intent = Intent(RuntimeEnvironment.getApplication(), NewCredentialsActivity::class.java)
            .putExtra("EXTRA_IS_LOGIN", false)
        val controller = Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).create()
        val activity = controller.get()
        val emailField = activity.findViewById<TextInputLayout>(R.id.input_email).editText
        val passwordField = activity.findViewById<TextInputLayout>(R.id.input_password).editText

        assertArrayEquals(arrayOf(View.AUTOFILL_HINT_EMAIL_ADDRESS), emailField!!.autofillHints)
        val passwordHints = passwordField!!.autofillHints.orEmpty().toList()
        assertEquals(NewCredentialsActivity.AUTOFILL_HINT_NEW_PASSWORD, passwordHints.firstOrNull())
        assertFalse(passwordHints.contains(View.AUTOFILL_HINT_PASSWORD))
        controller.destroy()
    }

    @Test
    @Config(sdk = [23])
    fun authLayoutsInflateCleanlyOnApi23() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Style_Default)
        val inflater = LayoutInflater.from(context)

        assertNotNull(inflater.inflate(R.layout.fragment_login, null))
        assertNotNull(inflater.inflate(R.layout.fragment_signup, null))
        assertNotNull(inflater.inflate(R.layout.new_activity_credentials, null))
    }
}
