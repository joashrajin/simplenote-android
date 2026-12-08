package com.automattic.simplenote.networking

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.io.IOException

class SimpleHttpTest {
    private val client: OkHttpClient = mock()
    private val call: Call = mock()
    private val http = SimpleHttp(client)

    @Test
    fun `firePostRequest posts JSON to the app endpoint and returns the executed response`() {
        val response = response("""{"ok":true}""")
        whenever(client.newCall(any())).thenReturn(call)
        whenever(call.execute()).thenReturn(response)

        val result = http.firePostRequest(
            "account/complete-login",
            mapOf("username" to "person@example.com", "auth_code" to 42, "remember" to true)
        )

        assertSame(response, result)
        val request = capturedRequest()
        assertEquals("https://app.simplenote.com/account/complete-login", request.url.toString())
        assertEquals("POST", request.method)
        assertEquals("application/json; charset=utf-8", request.header("Content-Type"))
        assertEquals("application/json; charset=utf-8", request.body!!.contentType().toString())
        val json = JSONObject(request.body!!.readText())
        assertEquals("person@example.com", json.getString("username"))
        assertEquals(42, json.getInt("auth_code"))
        assertEquals(true, json.getBoolean("remember"))
        verify(call).execute()
    }

    @Test
    fun `firePostRequest serializes nested maps and lists into the JSON body`() {
        whenever(client.newCall(any())).thenReturn(call)
        whenever(call.execute()).thenReturn(response("{}"))

        http.firePostRequest(
            "path",
            mapOf("metadata" to mapOf("source" to "test"), "tags" to listOf("one", "two"))
        )

        val json = JSONObject(capturedRequest().body!!.readText())
        assertEquals("test", json.getJSONObject("metadata").getString("source"))
        assertEquals("one", json.getJSONArray("tags").getString(0))
        assertEquals("two", json.getJSONArray("tags").getString(1))
    }

    @Test
    fun `firePostRequest rejects a non-finite number before making a call`() {
        val body = mapOf("bad" to Double.NaN)

        val exception = runCatching { http.firePostRequest("path", body) }.exceptionOrNull()

        assertTrue(exception is IllegalArgumentException)
        assertEquals("Cannot construct json with supplied map: $body", exception?.message)
        verifyNoInteractions(client)
    }

    @Test
    fun `firePostRequest propagates an IOException from the client`() {
        val failure = IOException("offline")
        whenever(client.newCall(any())).thenReturn(call)
        whenever(call.execute()).thenThrow(failure)

        val exception = runCatching { http.firePostRequest("path", emptyMap()) }.exceptionOrNull()

        assertSame(failure, exception)
    }

    private fun capturedRequest(): Request {
        val captor = argumentCaptor<Request>()
        verify(client).newCall(captor.capture())
        return captor.firstValue
    }

    private fun response(body: String): Response = Response.Builder()
        .request(Request.Builder().url("https://app.simplenote.com/path").build())
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(body.toResponseBody())
        .build()

    private fun RequestBody.readText(): String = Buffer().also { writeTo(it) }.readUtf8()
}
