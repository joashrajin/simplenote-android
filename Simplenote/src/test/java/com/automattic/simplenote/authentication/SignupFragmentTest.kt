package com.automattic.simplenote.authentication

import android.app.Application
import okhttp3.HttpUrl
import okhttp3.RequestBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SignupFragmentTest {
    @Test
    fun buildUrlPointsAtTheSignupEndpoint() {
        val fragment = SignupFragment()
        val url = ReflectionHelpers.callInstanceMethod<HttpUrl>(fragment, "buildUrl")

        assertEquals("https", url.scheme)
        assertEquals("app.simplenote.com", url.host)
        assertEquals("/account/request-signup", url.encodedPath)
    }

    @Test
    fun buildJsonBodySendsTheEmailAsUsernameJson() {
        val fragment = SignupFragment()
        val body = ReflectionHelpers.callInstanceMethod<RequestBody>(
            fragment,
            "buildJsonBody",
            ReflectionHelpers.ClassParameter.from(String::class.java, "ada@example.com")
        )
        val buffer = Buffer()
        body.writeTo(buffer)

        assertEquals("application/json; charset=utf-8", body.contentType()?.toString())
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
        assertFalse(isValid("not-an-email"))
        assertFalse(isValid(""))
    }

    @Test
    fun getLanguageReturnsTheDefaultLocaleLanguageTags() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val fragment = SignupFragment()
            val language = ReflectionHelpers.callInstanceMethod<String>(fragment, "getLanguage")

            assertEquals(Locale.FRANCE.toLanguageTag(), language)
        } finally {
            Locale.setDefault(previousLocale)
        }
    }
}
