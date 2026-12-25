package com.automattic.simplenote.utils

import android.app.Application
import android.os.LocaleList
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Pins the request shapes and handler contracts of the static account requests. OkHttp client
 * construction is intercepted so no request leaves the test process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AccountNetworkUtilsTest {
    private val defaultLocale = Locale.getDefault()

    @After
    fun restoreLocale() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun deleteAccountPostsJsonWithAcceptLanguageToTheHttpsEndpoint() {
        val handler = mock<DeleteAccountRequestHandler>()
        val recorder = recordCall { AccountNetworkUtils.makeDeleteAccountRequest(EMAIL, TOKEN, handler) }

        val request = recorder.request!!
        assertEquals("POST", request.method)
        assertEquals("https://app.simplenote.com/account/request-delete", request.url.toString())
        assertEquals("application/json; charset=utf-8", request.body!!.contentType().toString())
        val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        val json = JSONObject(body)
        assertEquals(EMAIL, json.getString("username"))
        assertEquals(TOKEN, json.getString("token"))
        assertEquals(languageTags(), request.header("Accept-Language"))
    }

    @Test
    fun deleteAccountRejectsNullOrBlankEmailAndTokenBeforeEnqueuing() {
        val handler = mock<DeleteAccountRequestHandler>()
        val invalidPairs = listOf(
            null to TOKEN,
            "" to TOKEN,
            "   " to TOKEN,
            EMAIL to null,
            EMAIL to "",
            EMAIL to "   ",
            null to null,
        )

        for ((email, token) in invalidPairs) {
            val recorder = recordCall {
                assertThrows(IllegalArgumentException::class.java) {
                    AccountNetworkUtils.makeDeleteAccountRequest(email, token, handler)
                }
            }
            assertNull(recorder.request)
            assertThrows(IllegalArgumentException::class.java) {
                AccountNetworkUtils.buildDeleteAccountRequest(email, token)
            }
        }
    }

    @Test
    fun deleteAccountTreats200And202AsSuccessAndOtherCodesAsFailure() {
        val handler = mock<DeleteAccountRequestHandler>()
        val recorder = recordCall { AccountNetworkUtils.makeDeleteAccountRequest(EMAIL, TOKEN, handler) }

        recorder.callback!!.onResponse(recorder.call, response(200))
        recorder.callback!!.onResponse(recorder.call, response(202))
        recorder.callback!!.onResponse(recorder.call, response(404))
        recorder.callback!!.onFailure(recorder.call, IOException("offline"))

        verify(handler, times(2)).onSuccess()
        verify(handler, times(2)).onFailure()
    }

    @Test
    fun verificationEmailBase64EncodesTheEmailAndReportsTheRequestUrl() {
        val handler = mock<AccountVerificationEmailHandler>()
        val recorder = recordCall { AccountNetworkUtils.makeSendVerificationEmailRequest(EMAIL, handler) }
        val expectedUrl = "https://app.simplenote.com/account/verify-email/$encodedEmail"

        assertEquals(expectedUrl, recorder.request!!.url.toString())

        recorder.callback!!.onResponse(recorder.call, response(200))

        verify(handler).onSuccess(expectedUrl)
    }

    @Test
    fun verificationEmailTreatsAnythingBut200AsAnErrorWithTheCode() {
        val handler = mock<AccountVerificationEmailHandler>()
        val recorder = recordCall { AccountNetworkUtils.makeSendVerificationEmailRequest(EMAIL, handler) }
        val expectedUrl = "https://app.simplenote.com/account/verify-email/$encodedEmail"

        recorder.callback!!.onResponse(recorder.call, response(202))

        verify(handler).onFailure(
            argThat<Exception> { message == "Error code: 202" },
            eq(expectedUrl)
        )
    }

    @Test
    fun verificationEmailFailurePassesTheOriginalErrorAndUrl() {
        val handler = mock<AccountVerificationEmailHandler>()
        val recorder = recordCall { AccountNetworkUtils.makeSendVerificationEmailRequest(EMAIL, handler) }
        val expectedUrl = "https://app.simplenote.com/account/verify-email/$encodedEmail"
        val failure = IOException("offline")

        recorder.callback!!.onFailure(recorder.call, failure)

        verify(handler).onFailure(failure, expectedUrl)
    }

    @Test
    fun verificationEmailUsesThirtySecondReadTimeout() {
        val handler = mock<AccountVerificationEmailHandler>()
        val recorder = recordCall { AccountNetworkUtils.makeSendVerificationEmailRequest(EMAIL, handler) }

        assertEquals(30L, recorder.readTimeoutValue)
        assertEquals(TimeUnit.SECONDS, recorder.readTimeoutUnit)
    }

    @Test
    fun acceptLanguageUsesTheDeviceLanguageTagsRatherThanTheSingleLanguage() {
        Locale.setDefault(Locale.CANADA_FRENCH)
        val handler = mock<DeleteAccountRequestHandler>()
        val recorder = recordCall { AccountNetworkUtils.makeDeleteAccountRequest(EMAIL, TOKEN, handler) }

        val header = recorder.request!!.header("Accept-Language")!!
        assertEquals(languageTags(), header)
        assertNotEquals(Locale.getDefault().language, header)
    }

    private fun languageTags() = LocaleList.getDefault().toLanguageTags()

    private fun response(code: Int) = Response.Builder()
        .request(Request.Builder().url("https://app.simplenote.com").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test response")
        .build()

    private fun recordCall(action: () -> Unit): RecordedCall {
        val recorder = RecordedCall()
        val construction = mockConstruction(OkHttpClient::class.java) { client, _ ->
            val builder = mock<OkHttpClient.Builder>()
            whenever(client.newBuilder()).thenReturn(builder)
            whenever(builder.readTimeout(any<Long>(), any<TimeUnit>())).thenAnswer { invocation ->
                recorder.readTimeoutValue = invocation.getArgument(0)
                recorder.readTimeoutUnit = invocation.getArgument(1)
                builder
            }
            whenever(builder.build()).thenReturn(client)

            val call = mock<Call>()
            recorder.call = call
            whenever(client.newCall(any())).thenAnswer { invocation ->
                recorder.request = invocation.getArgument(0)
                call
            }
            doAnswer { recorder.request }.`when`(call).request()
            doAnswer { invocation ->
                recorder.callback = invocation.getArgument(0)
                null
            }.`when`(call).enqueue(any())
        }
        try {
            action()
        } finally {
            construction.close()
        }
        return recorder
    }

    private class RecordedCall {
        lateinit var call: Call
        var request: Request? = null
        var callback: Callback? = null
        var readTimeoutValue: Long? = null
        var readTimeoutUnit: TimeUnit? = null
    }

    private companion object {
        const val EMAIL = "person@example.com"
        const val TOKEN = "token-123"
        val encodedEmail: String
            get() = Base64.getEncoder().encodeToString(EMAIL.toByteArray(StandardCharsets.UTF_8))
    }
}
