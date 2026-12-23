package com.automattic.simplenote

import android.app.Application
import android.content.Context
import com.automattic.android.tracks.TracksClient
import com.simperium.android.WebSocketManager
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

// robolectric.properties registers these shadows for every Robolectric test. Each one stops a library that the
// Simplenote application starts from leaving something that never ends, which would otherwise hold that test's
// application, its last activity and their themes for the rest of the run.

/**
 * A real [TracksClient] starts three threads that never end and hold the context it was given. Without a client,
 * AnalyticsTrackerNosara drops events, as it does when Tracks is not configured.
 */
@Implements(value = TracksClient::class, isInAndroidSdk = false)
class ShadowTracksClient {
    companion object {
        @JvmStatic
        @Implementation
        @Suppress("UNUSED_PARAMETER")
        fun getClient(context: Context?): TracksClient? = null
    }
}

/**
 * Starting Sentry gives it a file observer, and Robolectric's file observer thread waits for file events forever,
 * even once the observer stops. Unit tests send no crash reports, so the crash logging library starts no Sentry.
 */
@Implements(
    className = "com.automattic.android.tracks.crashlogging.internal.SentryErrorTrackerWrapper",
    isInAndroidSdk = false
)
class ShadowSentryErrorTrackerWrapper {
    @Implementation
    @Suppress("UNUSED_PARAMETER")
    fun initialize(context: Application, configure: (Any?) -> Unit) = Unit
}

/**
 * Simperium's web socket goes through a process-wide network thread that keeps every socket it opened, and each
 * socket holds its application. Unit tests talk to no server, so the socket never opens and Simperium stays
 * connecting.
 */
@Implements(className = "com.simperium.android.AsyncWebSocketProvider", isInAndroidSdk = false)
class ShadowAsyncWebSocketProvider {
    @Implementation
    @Suppress("UNUSED_PARAMETER")
    fun connect(listener: WebSocketManager.ConnectionListener) = Unit
}
