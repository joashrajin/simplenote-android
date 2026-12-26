package com.automattic.simplenote

import android.app.Application
import android.content.Context
import com.automattic.android.tracks.TracksClient
import com.simperium.android.WebSocketManager
import com.simperium.client.Channel
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.Executor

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

/**
 * Simperium gives every client a pool of threads, every bucket it syncs a thread and a timer, and its socket more
 * timers, none of which ends by itself. Every client a test builds has a [WebSocketManager] that leads to all of
 * them, so this keeps those for [StopSimperiumThreadsBetweenTests].
 */
@Implements(value = WebSocketManager::class, isInAndroidSdk = false)
class ShadowWebSocketManager {
    @RealObject
    private lateinit var manager: WebSocketManager

    @Implementation
    @Suppress("LongParameterList")
    fun __constructor__(
        executor: Executor,
        appId: String?,
        sessionId: String?,
        serializer: Channel.Serializer,
        provider: WebSocketManager.ConnectionProvider,
        context: Context?,
    ) {
        Shadow.invokeConstructor(
            WebSocketManager::class.java,
            manager,
            ClassParameter.from(Executor::class.java, executor),
            ClassParameter.from(String::class.java, appId),
            ClassParameter.from(String::class.java, sessionId),
            ClassParameter.from(Channel.Serializer::class.java, serializer),
            ClassParameter.from(WebSocketManager.ConnectionProvider::class.java, provider),
            ClassParameter.from(Context::class.java, context),
        )
        synchronized(built) { built.add(manager) }
    }

    companion object {
        private val built = mutableListOf<WebSocketManager>()

        /** The managers built since the last call. */
        fun takeBuilt(): List<WebSocketManager> = synchronized(built) { built.toList().also { built.clear() } }
    }
}
