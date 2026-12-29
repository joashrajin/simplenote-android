package com.automattic.simplenote.networking

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.automattic.simplenote.utils.AppLog
import com.simperium.android.WebSocketManager
import com.simperium.android.WebSocketManager.Connection
import com.simperium.android.WebSocketManager.ConnectionListener
import com.simperium.android.WebSocketManager.ConnectionProvider
import com.simperium.client.Channel
import java.io.IOException
import java.util.concurrent.Executor

/**
 * Simperium's [WebSocketManager], with what it lacks to get a connection back. It sends heartbeats and never looks for
 * the answers, so a connection that was lost without an error stays in use.
 *
 * The watch over [sockets] sits next to them, so that what is [around] it never hears of a socket that was given up.
 */
class WatchedWebSocketManager(
    executor: Executor,
    appId: String?,
    sessionId: String?,
    serializer: Channel.Serializer,
    sockets: ConnectionProvider,
    around: (ConnectionProvider) -> ConnectionProvider,
    context: Context,
) : WebSocketManager(executor, appId, sessionId, serializer, around(SocketWatch().guard(sockets)), context)

/**
 * Gives up on the current socket if a heartbeat isn't answered. Its waits run on the main looper's clock, which doesn't
 * wake the device.
 */
private class SocketWatch {
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var current: WatchedSocket? = null

    // How long the answer to a heartbeat may take.
    @Volatile
    private var replyMillis = REPLY_MILLIS

    fun guard(sockets: ConnectionProvider) = ConnectionProvider { listener ->
        val socket = WatchedSocket(listener)
        current?.abandon()
        current = socket
        sockets.connect(socket)
    }

    private fun log(message: String) = AppLog.add(AppLog.Type.NETWORK, message)

    /** One socket, between Simperium and what opens it. Nothing more of it reaches Simperium once it [isGone]. */
    private inner class WatchedSocket(private val listener: ConnectionListener) : ConnectionListener, Connection {
        @Volatile
        var isGone = false
            private set

        @Volatile
        private var connection: Connection? = null

        // When the heartbeat that has no answer yet was sent.
        private var heartbeatSentAt: Long? = null

        private val unanswered = Runnable {
            if (this === current && isAwaitingReply()) {
                log("Heartbeat unanswered, reconnecting")
                // A connection that is only slow gets longer the next time, so that it isn't dropped again and again.
                replyMillis = minOf(replyMillis * 2, MAX_REPLY_MILLIS)
                giveUp()
            }
        }

        override fun onConnect(connection: Connection) {
            if (isGone) {
                connection.close()
                return
            }

            this.connection = connection
            listener.onConnect(this)

            // Given up while Simperium was taking it, which would leave it with a socket that is closed.
            if (isGone && this === current) listener.onDisconnect(null)
        }

        override fun onMessage(message: String) {
            if (isGone) return
            heard(message)
            listener.onMessage(message)
        }

        override fun onDisconnect(exception: Exception?) {
            if (retire()) listener.onDisconnect(exception)
        }

        override fun onError(exception: Exception) {
            if (retire()) listener.onError(exception)
        }

        override fun send(message: String) {
            if (message.startsWith(HEARTBEAT_PREFIX)) awaitReply()
            connection?.send(message)
        }

        override fun close() {
            stopWaiting()
            connection?.close()
        }

        fun giveUp() {
            val open = connection
            if (!retire()) return

            open?.close()

            if (open == null) {
                listener.onError(IOException("Gave up connecting"))
            } else {
                listener.onDisconnect(null)
            }
        }

        /** Closes it without a word to Simperium, which has asked for another one. */
        fun abandon() {
            if (retire()) connection?.close()
        }

        @Synchronized
        private fun retire(): Boolean {
            if (isGone) return false
            isGone = true
            stopWaiting()
            return true
        }

        @Synchronized
        private fun awaitReply() {
            if (isGone || heartbeatSentAt != null) return
            heartbeatSentAt = SystemClock.uptimeMillis()
            handler.postDelayed(unanswered, replyMillis)
        }

        @Synchronized
        private fun isAwaitingReply() = heartbeatSentAt != null

        // Any message shows that the connection lives.
        @Synchronized
        private fun heard(message: String) {
            val sentAt = heartbeatSentAt ?: return
            val isInTime = SystemClock.uptimeMillis() - sentAt <= REPLY_MILLIS
            if (isInTime && message.startsWith(HEARTBEAT_PREFIX)) replyMillis = REPLY_MILLIS
            stopWaiting()
        }

        @Synchronized
        private fun stopWaiting() {
            heartbeatSentAt = null
            handler.removeCallbacks(unanswered)
        }
    }

    private companion object {
        const val HEARTBEAT_PREFIX = "h:"
        const val REPLY_MILLIS = 10_000L
        const val MAX_REPLY_MILLIS = 160_000L
    }
}
