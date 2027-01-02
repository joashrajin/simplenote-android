package com.automattic.simplenote.authentication

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import com.automattic.simplenote.HiltTestActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.LoginLinkRequests
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SignInFragmentTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private var scenario: ActivityScenario<HiltTestActivity>? = null

    @After
    fun tearDown() {
        scenario?.close()
    }

    @Test
    fun oauthStateIsSavedForRestoration() {
        val savedState = Bundle()
        val fragment = SignInFragment()
        ReflectionHelpers.setField(fragment, "authState", AUTH_STATE)

        fragment.onSaveInstanceState(savedState)

        assertEquals(AUTH_STATE, savedState.getString(STATE_AUTH_STATE))
    }

    @Test
    fun whitespacePaddedEmailEnablesCtaAndRecordsTrimmedLoginRequestOnKeyboardDone() {
        val activeScenario = launchSignInFragment()
        setNetworkAvailable(activeScenario, true)

        activeScenario.onActivity { activity ->
            LoginLinkRequests.clear(activity)
            val emailEditText = activity.findViewById<EditText>(R.id.email_edit_text)
            val button = activity.findViewById<Button>(R.id.button)

            emailEditText.setText("  user@example.com  ")

            assertTrue(button.isEnabled)
            assertEquals(EditorInfo.IME_ACTION_DONE, emailEditText.imeOptions)

            emailEditText.onEditorAction(EditorInfo.IME_ACTION_DONE)

            assertTrue(LoginLinkRequests.isRecentRequest(activity, "user@example.com"))
        }
    }

    @Test
    fun invalidEmailShowsInlineErrorOnFocusLossAndKeyboardDoneAndClearsOnEdit() {
        val activeScenario = launchSignInFragment()

        activeScenario.onActivity { activity ->
            val emailLayout = activity.findViewById<TextInputLayout>(R.id.input_email)
            val emailEditText = activity.findViewById<EditText>(R.id.email_edit_text)
            val button = activity.findViewById<Button>(R.id.button)
            val expectedError = activity.getString(R.string.simperium_error_email)

            emailEditText.setText("user@")
            assertFalse(button.isEnabled)

            emailEditText.onFocusChangeListener.onFocusChange(emailEditText, false)
            assertEquals(expectedError, emailLayout.error)

            emailEditText.setText("user@e")
            assertNull(emailLayout.error)

            emailEditText.onEditorAction(EditorInfo.IME_ACTION_DONE)
            assertEquals(expectedError, emailLayout.error)
        }
    }

    @Test
    fun manualLoginPassesTrimmedEmailToNewCredentialsActivity() {
        val activeScenario = launchSignInFragment()

        activeScenario.onActivity { activity ->
            activity.findViewById<EditText>(R.id.email_edit_text).setText("  user@example.com  ")
            activity.findViewById<TextView>(R.id.sign_in_login_manually).performClick()

            val startedIntent = shadowOf(activity).nextStartedActivityForResult!!.intent
            assertEquals(NewCredentialsActivity::class.java.name, startedIntent.component?.className)
            assertEquals("user@example.com", startedIntent.getStringExtra(Intent.EXTRA_EMAIL))
            assertTrue(startedIntent.getBooleanExtra(NewCredentialsActivity.PREF_HIDE_EMAIL_FIELD, false))
        }
    }

    private fun launchSignInFragment(): ActivityScenario<HiltTestActivity> {
        return ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false)
            .also { launched ->
                scenario = launched
                launched.onActivity { activity ->
                    activity.setContentView(FrameLayout(activity).apply { id = R.id.fragment_container })
                    activity.supportFragmentManager.beginTransaction()
                        .add(R.id.fragment_container, SignInFragment(), SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG)
                        .commitNow()
                }
                ScreenshotHarness.settle()
            }
    }

    private fun setNetworkAvailable(activeScenario: ActivityScenario<HiltTestActivity>, available: Boolean) {
        activeScenario.onActivity { activity ->
            val connectivityManager = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = connectivityManager.activeNetwork
            if (available) {
                val capabilities = ShadowNetworkCapabilities.newInstance()
                shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                shadowOf(connectivityManager).setNetworkCapabilities(network, capabilities)
            } else {
                shadowOf(connectivityManager).setNetworkCapabilities(network, null)
            }
        }
    }

    private companion object {
        const val AUTH_STATE = "app-fixed-oauth-state"
        const val STATE_AUTH_STATE = "STATE_AUTH_STATE"
    }
}
