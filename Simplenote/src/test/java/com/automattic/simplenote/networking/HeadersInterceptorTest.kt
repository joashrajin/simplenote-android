package com.automattic.simplenote.networking

import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.Locale

@Suppress("DEPRECATION")
class HeadersInterceptorTest {
    private val defaultLocale = Locale.getDefault()

    @After
    fun restoreLocale() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun acceptLanguageUsesTheDefaultLocaleLanguageTag() {
        Locale.setDefault(Locale("fr", "CA"))
        val recorder = ChainRecorder(Request.Builder().url(URL).build())

        val response = HeadersInterceptor().intercept(recorder.chain)

        assertEquals("fr-CA", recorder.proceededRequest!!.header("Accept-Language"))
        assertSame(recorder.response, response)
    }

    @Test
    fun anExistingAcceptLanguageIsReplacedOnTheNewRequestOnly() {
        Locale.setDefault(Locale.GERMANY)
        val original = Request.Builder().url(URL).header("Accept-Language", "en-US").build()
        val recorder = ChainRecorder(original)

        HeadersInterceptor().intercept(recorder.chain)

        assertEquals("de-DE", recorder.proceededRequest!!.header("Accept-Language"))
        assertEquals(1, recorder.proceededRequest!!.headers("Accept-Language").size)
        assertEquals("en-US", original.header("Accept-Language"))
    }

    @Test
    fun aLocaleWithoutACountrySendsOnlyItsLanguage() {
        Locale.setDefault(Locale("ja"))
        val recorder = ChainRecorder(Request.Builder().url(URL).build())

        HeadersInterceptor().intercept(recorder.chain)

        assertEquals("ja", recorder.proceededRequest!!.header("Accept-Language"))
    }

    private class ChainRecorder(request: Request) {
        val chain: Interceptor.Chain = mock()
        var proceededRequest: Request? = null
        val response = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(204)
            .message("No Content")
            .build()

        init {
            whenever(chain.request()).thenReturn(request)
            whenever(chain.proceed(any<Request>())).thenAnswer { invocation ->
                proceededRequest = invocation.getArgument(0)
                response
            }
        }
    }

    private companion object {
        const val URL = "https://app.simplenote.com/account/complete-login"
    }
}
