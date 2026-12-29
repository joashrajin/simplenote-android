package com.automattic.simplenote.networking

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.automattic.simplenote.utils.AppLog
import com.simperium.android.WebSocketManager
import com.simperium.android.WebSocketManager.Connection
import com.simperium.android.WebSocketManager.ConnectionListener
import com.simperium.android.WebSocketManager.ConnectionProvider
import com.simperium.client.Bucket
import com.simperium.client.Channel
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

/**
 * Simperium's [WebSocketManager], with what it lacks to get a connection back. It sends heartbeats and never looks for
 * the answers, so a connection that was lost without an error stays in use. It takes no request to connect while it
 * holds a socket, also one on a network that the device has left. And it only tries a failed connect again if the
 * failure is an [IOException], which a timeout or a refused handshake isn't.
 *
 * The watch over [sockets] sits next to them, so that what is [around] it never hears of a socket that was given up.
 */
class WatchedWebSocketManager private constructor(
    executor: Executor,
    appId: String?,
    sessionId: String?,
    serializer: Channel.Serializer,
    sockets: ConnectionProvider,
    around: (ConnectionProvider) -> ConnectionProvider,
    context: Context,
    private val watch: SocketWatch,
) : WebSocketManager(executor, appId, sessionId, serializer, around(watch.guard(sockets)), context) {
    constructor(
        executor: Executor,
        appId: String?,
        sessionId: String?,
        serializer: Channel.Serializer,
        sockets: ConnectionProvider,
        around: (ConnectionProvider) -> ConnectionProvider,
        context: Context,
    ) : this(executor, appId, sessionId, serializer, sockets, around, context, SocketWatch(context))

    private val channels = CopyOnWriteArrayList<Channel>()

    // The channels that have asked for a socket and not given it up.
    private val waiting = Collections.newSetFromMap(ConcurrentHashMap<Channel, Boolean>())

    init {
        watch.reconnect = ::connect
    }

    override fun connect() {
        watch.start()
        super.connect()
    }

    // Also what Simperium does once no bucket is started, and after a rejected login.
    override fun disconnect() {
        super.disconnect()
        watch.stop()
    }

    override fun buildChannel(bucket: Bucket<*>): Channel = super.buildChannel(bucket).also { channels.add(it) }

    override fun onOpen(channel: Channel) {
        waiting.add(channel)
        super.onOpen(channel)
    }

    // Simperium only disconnects here if it is connected or connecting. Between two attempts it would go on trying, in
    // the background too.
    override fun onClose(channel: Channel) {
        waiting.remove(channel)
        super.onClose(channel)
        if (waiting.isEmpty() && channels.none { it.isStarted }) disconnect()
    }
}

/**
 * Gives up on the current socket if a heartbeat isn't answered, or if the default network is no longer the one that the
 * socket was opened on. It asks for another only while Simperium has not disconnected. Its waits run on the main
 * looper's clock, which doesn't wake the device.
 */
private class SocketWatch(context: Context) {
    lateinit var reconnect: () -> Unit

    private val handler = Handler(Looper.getMainLooper())
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    @Volatile
    private var current: WatchedSocket? = null

    @Volatile
    private var isStopped = false

    // How long the answer to a heartbeat may take.
    @Volatile
    private var replyMillis = REPLY_MILLIS

    // Connects in a row that failed in a way that Simperium doesn't try again.
    @Volatile
    private var failures = 0

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    // Only the main thread uses it.
    private var defaultNetwork: Network? = null

    // Several callbacks come for one change, so this waits for the last of them.
    private val checkNetwork = Runnable { onDefaultNetworkSettled() }

    fun guard(sockets: ConnectionProvider) = ConnectionProvider { listener ->
        val socket = WatchedSocket(listener, connectivity?.activeNetwork)
        current?.abandon()
        current = socket
        sockets.connect(socket)
    }

    @Synchronized
    fun start() {
        isStopped = false
        if (networkCallback == null) networkCallback = watchDefaultNetwork()
    }

    fun stop() {
        synchronized(this) {
            isStopped = true
            failures = 0
            networkCallback?.let { unwatch(it) }
            networkCallback = null
        }
        handler.removeCallbacks(checkNetwork)
        // Nothing waits for an attempt now, and Simperium makes no other before it has heard of the end of this one.
        current?.giveUpAttempt()
    }

    // Simperium asks this before it connects, and gives up without a retry if the answer is no.
    @Suppress("DEPRECATION")
    private fun onDefaultNetworkSettled() {
        val socket = current ?: return
        if (isStopped || socket.network == null || socket.network == defaultNetwork) return
        if (connectivity?.activeNetworkInfo?.isConnected != true) return

        log("Network changed, reconnecting")
        replyMillis = REPLY_MILLIS
        failures = 0
        // Nothing to give up if it is gone already, and Simperium then waits to try again.
        socket.giveUp()
        reconnect()
    }

    private fun watchDefaultNetwork(): ConnectivityManager.NetworkCallback? {
        val manager = connectivity ?: return null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Before Android 7 this hears of every network, not only of the default one.
                val default = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) network else manager.activeNetwork
                handler.post {
                    defaultNetwork = default ?: return@post
                    handler.removeCallbacks(checkNetwork)
                    handler.postDelayed(checkNetwork, NETWORK_SETTLE_MILLIS)
                }
            }
        }

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                manager.registerDefaultNetworkCallback(callback)
            } else {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                manager.registerNetworkCallback(request, callback)
            }
            callback
        } catch (exception: RuntimeException) {
            // Some devices refuse it. The heartbeats still find a lost connection.
            log("Can't watch the network: $exception")
            null
        }
    }

    private fun unwatch(callback: ConnectivityManager.NetworkCallback) {
        try {
            connectivity?.unregisterNetworkCallback(callback)
        } catch (exception: RuntimeException) {
            log("Can't stop watching the network: $exception")
        }
    }

    private fun log(message: String) = AppLog.add(AppLog.Type.NETWORK, message)

    /** One socket, between Simperium and what opens it. Nothing more of it reaches Simperium once it [isGone]. */
    private inner class WatchedSocket(
        private val listener: ConnectionListener,
        val network: Network?,
    ) : ConnectionListener, Connection {
        @Volatile
        var isGone = false
            private set

        @Volatile
        private var connection: Connection? = null

        // When the heartbeat that has no answer yet was sent.
        private var heartbeatSentAt: Long? = null

        // A failure that Simperium hasn't been told of yet.
        private var report: Runnable? = null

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
            failures = 0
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
            if (isGone) return

            if (exception is IOException) {
                if (retire()) listener.onError(exception)
                return
            }

            // Told at once the first time. After that later each time, on top of Simperium's own delay.
            val holdMillis = if (failures == 0) 0L else minOf(HOLD_MILLIS shl minOf(failures - 1, 4), MAX_HOLD_MILLIS)
            failures++
            log("Connect failed: $exception")
            val tell = Runnable {
                if (retire()) listener.onError(IOException("Couldn't connect", exception))
            }

            if (holdMillis == 0L) {
                tell.run()
            } else {
                synchronized(this) { report = tell }
                handler.postDelayed(tell, holdMillis)
            }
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

        fun giveUpAttempt() {
            if (connection == null) giveUp()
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
            report?.let(handler::removeCallbacks)
            report = null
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
        const val NETWORK_SETTLE_MILLIS = 500L
        const val HOLD_MILLIS = 3_000L
        const val MAX_HOLD_MILLIS = 30_000L
    }
}
