package com.automattic.simplenote

import android.app.Application
import android.os.Looper
import com.simperium.android.WebSocketManager
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimperiumWebSocketInUnitTestsTest {
    // robolectric.properties registers ShadowAsyncWebSocketProvider for every unit test, so Simperium opens no web
    // socket, whose network thread would hold the test's application for the rest of the run. Without the shadow, or
    // if Simperium changes connect so that the shadow no longer matches it, connect asks the client for a web socket.
    @Test
    fun connectingAsksForNoWebSocket() {
        // AndroidAsync is not on the test compile classpath, and Simperium's provider is package-private.
        val clientClass = Class.forName("com.koushikdutta.async.http.AsyncHttpClient")
        val client = Mockito.mock(clientClass)
        val provider = Class.forName("com.simperium.android.AsyncWebSocketProvider")
            .getDeclaredConstructor(String::class.java, String::class.java, clientClass)
            .apply { isAccessible = true }
            .newInstance("app-id", "session-id", client) as WebSocketManager.ConnectionProvider
        val listener = mock<WebSocketManager.ConnectionListener>()

        provider.connect(listener)
        shadowOf(Looper.getMainLooper()).idle()

        verifyNoInteractions(client, listener)
    }
}
