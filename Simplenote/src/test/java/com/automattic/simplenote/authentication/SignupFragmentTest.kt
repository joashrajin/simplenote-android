package com.automattic.simplenote.authentication

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.LoginLinkRequests
import com.google.android.material.textfield.TextInputLayout
import okhttp3.Call
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import java.util.Locale
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SignupFragmentTest {
    @Test
    fun buildCallPostsToTheSignupEndpoint() {
        val fragment = SignupFragment()
        val request = fragment.buildCall("ada@example.com")

        assertEquals("POST", request.method)
        assertEquals("https", request.url.scheme)
        assertEquals("app.simplenote.com", request.url.host)
        assertEquals("/account/request-signup", request.url.encodedPath)
    }

    @Test
    fun buildCallSendsTheEmailAsUsernameJson() {
        val fragment = SignupFragment()
        val request = fragment.buildCall("ada@example.com")
        val body = requireNotNull(request.body)
        val buffer = Buffer()
        body.writeTo(buffer)

        assertEquals("application/json; charset=utf-8", body.contentType()?.toString())
        assertEquals("""{"username":"ada@example.com"}""", buffer.readUtf8())
    }

    @Test
    fun buildCallTrimsSurroundingWhitespaceFromEmail() {
        val fragment = SignupFragment()
        val request = fragment.buildCall("  ada@example.com  ")
        val body = requireNotNull(request.body)
        val buffer = Buffer()
        body.writeTo(buffer)

        assertEquals("""{"username":"ada@example.com"}""", buffer.readUtf8())
    }

    @Test
    fun isValidEmailUsesTheAndroidEmailPattern() {
        val fragment = SignupFragment()

        fun isValid(email: CharSequence) = ReflectionHelpers.callInstanceMethod<Boolean>(
            fragment,
            "isValidEmail",
            ReflectionHelpers.ClassParameter.from(CharSequence::class.java, email)
        )

        assertTrue(isValid("ada@example.com"))
        assertTrue(isValid("  ada@example.com  "))
        assertFalse(isValid("not-an-email"))
        assertFalse(isValid(""))
    }

    @Test
    fun buildCallSetsAcceptLanguageToTheDefaultLocaleLanguageTags() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val fragment = SignupFragment()
            val request = fragment.buildCall("ada@example.com")

            assertEquals(Locale.FRANCE.toLanguageTag(), request.header("Accept-Language"))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun invalidEmailShowsInlineErrorOnFocusLossAndKeyboardDoneAndClearsOnEdit() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = mountSignupFragment(controller.get())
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
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun keyboardDoneSubmitsTrimmedEmailAndRecordsLoginLinkRequest() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = mountSignupFragment(controller.get())
            setNetworkAvailable(activity, true)
            LoginLinkRequests.clear(activity)

            val emailEditText = activity.findViewById<EditText>(R.id.email_edit_text)
            val button = activity.findViewById<Button>(R.id.button)
            emailEditText.setText("  user@example.com  ")

            assertTrue(button.isEnabled)
            assertEquals(EditorInfo.IME_ACTION_DONE, emailEditText.imeOptions)

            var capturedBody: String? = null
            mockConstruction(OkHttpClient::class.java) { client, _ ->
                val builder = mock<OkHttpClient.Builder>()
                whenever(client.newBuilder()).thenReturn(builder)
                whenever(builder.readTimeout(any<Long>(), any<TimeUnit>())).thenReturn(builder)
                whenever(builder.build()).thenReturn(client)
                val call = mock<Call>()
                whenever(client.newCall(any())).thenAnswer { invocation ->
                    val request = invocation.getArgument<okhttp3.Request>(0)
                    val buffer = Buffer()
                    request.body?.writeTo(buffer)
                    capturedBody = buffer.readUtf8()
                    call
                }
            }.use {
                emailEditText.onEditorAction(EditorInfo.IME_ACTION_DONE)
                shadowOf(Looper.getMainLooper()).idle()
            }

            assertEquals("""{"username":"user@example.com"}""", capturedBody)
            assertTrue(LoginLinkRequests.isRecentRequest(activity, "user@example.com"))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun mountSignupFragment(activity: FragmentActivity): FragmentActivity {
        activity.setTheme(R.style.Theme_Simplestyle)
        activity.setContentView(FrameLayout(activity).apply { id = R.id.fragment_container })
        activity.supportFragmentManager.beginTransaction()
            .add(R.id.fragment_container, SignupFragment(), SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG)
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun setNetworkAvailable(activity: FragmentActivity, available: Boolean) {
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
