package com.automattic.simplenote.authentication

import android.app.Application
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SignupFragmentTest {
    @Test
    fun detachedFragmentClosesDeliveredResponse() {
        val fragment = SignupFragment()
        val body: ResponseBody = mock()
        val response = Response.Builder()
            .request(Request.Builder().url("https://app.simplenote.com/signup").build())
            .protocol(Protocol.HTTP_1_1)
            .code(503)
            .message("Service Unavailable")
            .body(body)
            .build()
        val callback = ReflectionHelpers.callInstanceMethod<Callback>(
            fragment,
            "buildCallback",
            ReflectionHelpers.ClassParameter.from(String::class.java, "test@example.com")
        )

        callback.onResponse(mock<Call>(), response)

        verify(body).close()
    }
}
