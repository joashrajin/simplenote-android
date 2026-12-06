package com.automattic.simplenote

import android.app.Application
import com.automattic.simplenote.utils.WordPressUtils
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WordPressDialogFragmentTest {
    @Test
    fun detachedFetchSitesCallbackClosesDeliveredResponse() {
        val fragment = WordPressDialogFragment()
        val capturedCallback = AtomicReference<Callback>()

        mockStatic(WordPressUtils::class.java).use { wordPressUtils ->
            wordPressUtils.`when`<Void> { WordPressUtils.getSites(isNull(), any()) }
                .thenAnswer { invocation ->
                    capturedCallback.set(invocation.getArgument(1))
                    null
                }

            ReflectionHelpers.callInstanceMethod<Unit>(fragment, "fetchSitesFromAPI")
        }

        val callback = capturedCallback.get()
        assertNotNull(callback)
        val body: ResponseBody = mock()
        val response = Response.Builder()
            .request(Request.Builder().url("https://public-api.wordpress.com/rest/v1.1/me/sites").build())
            .protocol(Protocol.HTTP_1_1)
            .code(503)
            .message("Service Unavailable")
            .body(body)
            .build()

        callback.onResponse(mock<Call>(), response)

        verify(body).close()
    }
}
