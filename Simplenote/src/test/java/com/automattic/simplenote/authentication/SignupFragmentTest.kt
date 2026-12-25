package com.automattic.simplenote.authentication

import android.app.Application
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
}
