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
 * holds a socket, also one on a network that the device has left. It only tries a failed connect again if the failure
 * is an [IOException], which a timeout or a refused handshake isn't. And a channel that was first started on an open
 * socket doesn't start again on the next one.
 *
 * Without a channel that is started, or waiting to be, a lost socket or a failed connect stays with Simperium.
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
        traffic: () -> Traffic?,
    ) : this(executor, appId, sessionId, serializer, sockets, around, context, SocketWatch(context, traffic))

    private val channels = CopyOnWriteArrayList<Channel>()

    // The channels that are started, or waiting for a socket to start on.
    private val wanted = Collections.newSetFromMap(ConcurrentHashMap<Channel, Boolean>())

    init {
        watch.isWanted = { wanted.isNotEmpty() }
        watch.reconnect = ::connect
    }

    override fun connect() {
        if (wanted.isNotEmpty()) watch.start()
        super.connect()
    }

    // Also what Simperium does once no bucket is started, and after a rejected login.
    override fun disconnect() {
        super.disconnect()
        watch.stop()
    }

    override fun buildChannel(bucket: Bucket<*>): Channel = super.buildChannel(bucket).also { channels.add(it) }

    override fun onOpen(channel: Channel) {
        want(channel)
        super.onOpen(channel)
    }

    // A channel that is started on an open socket says so with nothing but its first message.
    override fun onMessage(event: Channel.MessageEvent) {
        val channel = event.source as Channel
        // A channel can have been stopped since it wrote the message, on another thread.
        if (event.message.startsWith(INIT_PREFIX) && channel.isStarted) {
            want(channel)
            if (!channel.isStarted) unwant(channel)
        }
        super.onMessage(event)
    }

    // Simperium only disconnects here if it is connected or connecting. Between two attempts it would go on trying, in
    // the background too.
    override fun onClose(channel: Channel) {
        wanted.remove(channel)
        super.onClose(channel)
        disconnectIfNothingIsWanted()
    }

    // A channel can still say that it is started on a socket that is gone, and would then not start on this one.
    override fun onConnect() {
        channels.forEach { it.onDisconnect() }
        super.onConnect()
        // A stop can land meanwhile, and the loop may still hold a channel that it has taken out.
        wanted.forEach { if (it in wanted && isConnected) it.start() }
    }

    private fun want(channel: Channel) {
        if (wanted.add(channel)) watch.resume()
    }

    private fun unwant(channel: Channel) {
        wanted.remove(channel)
        disconnectIfNothingIsWanted()
    }

    private fun disconnectIfNothingIsWanted() {
        if (wanted.isEmpty() && channels.none { it.isStarted }) disconnect()
    }

    private companion object {
        const val INIT_PREFIX = "init:"
    }
}

/**
 * Gives up on the current socket if a heartbeat isn't answered and nothing is being transferred, or if the default
 * network is no longer the one that the socket was opened on. It only does so while [isWanted], and asks for another
 * only while Simperium has not disconnected. Its waits run on the main looper's clock, which doesn't wake the device.
 */
private class SocketWatch(context: Context, private val traffic: () -> Traffic?) {
    lateinit var reconnect: () -> Unit
    lateinit var isWanted: () -> Boolean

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

    /** A channel needs the socket now. What was left alone while none did is taken up again. */
    fun resume() {
        start()
        current?.resumeWait()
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
        // Not the network that the callback names: before Android 8.1 that can be the one under a VPN.
        val active = connectivity?.activeNetwork ?: return
        if (isStopped || !isWanted() || socket.network == null || socket.network == active) return
        if (connectivity.activeNetworkInfo?.isConnected != true) return

        log("Network changed, reconnecting")
        replyMillis = REPLY_MILLIS
        failures = 0
        // Nothing to give up if it is gone already, and Simperium then waits to try again.
        socket.giveUp { if (!isStopped) reconnect() }
    }

    private fun watchDefaultNetwork(): ConnectivityManager.NetworkCallback? {
        val manager = connectivity ?: return null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                handler.removeCallbacks(checkNetwork)
                handler.postDelayed(checkNetwork, NETWORK_SETTLE_MILLIS)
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

        // Simperium is taking the socket, and can't be told of its end at the same time.
        private var isOpening = false
        private var afterOpening: (() -> Unit)? = null

        // Nothing behind the message that Simperium has in hand can be read, the answer to a heartbeat included.
        private var isDelivering = false

        // When the heartbeat that has no answer yet was sent, how long its answer may take, and until when that is.
        private var heartbeatSentAt: Long? = null
        private var limitMillis = 0L
        private var waitEndsAt = 0L
        private var isLastCheck = false

        // When the heartbeat was sent, or a message has come since.
        private var silentSince = 0L

        // What had been transferred when the wait began, and when its current step did.
        private var trafficAtStart: Traffic? = null
        private var trafficBefore: Traffic? = null

        // A failure that Simperium hasn't been told of yet.
        private var report: Runnable? = null

        private val unanswered = Runnable { onWaitStep() }

        override fun onConnect(connection: Connection) {
            if (!open(connection)) {
                connection.close()
                return
            }

            try {
                listener.onConnect(this)
            } finally {
                opened()?.invoke()
            }
        }

        // In one step with giving up, so that a connection is either closed by that or here.
        @Synchronized
        private fun open(connection: Connection): Boolean {
            if (isGone) return false
            this.connection = connection
            isOpening = true
            failures = 0
            return true
        }

        @Synchronized
        private fun opened() = afterOpening.also {
            isOpening = false
            afterOpening = null
        }

        override fun onMessage(message: String) {
            if (isGone) return
            startDelivery(message)
            try {
                listener.onMessage(message)
            } finally {
                endDelivery()
            }
        }

        override fun onDisconnect(exception: Exception?) {
            if (retire()) listener.onDisconnect(exception)
        }

        override fun onError(exception: Exception) {
            if (isGone) return

            if (exception is IOException || !isWanted()) {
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

        /**
         * Tells Simperium that it is lost, then does [then]. While Simperium is taking it, the socket's thread does
         * both once that is done.
         */
        fun giveUp(then: () -> Unit = {}) {
            val isRetired = synchronized(this) {
                if (isOpening) {
                    afterOpening = { giveUp(then) }
                    return
                }
                retire()
            }

            if (isRetired) {
                val open = connection
                open?.close()

                if (open == null) {
                    listener.onError(IOException("Gave up connecting"))
                } else {
                    listener.onDisconnect(null)
                }
            }
            then()
        }

        fun giveUpAttempt() {
            if (connection == null) giveUp()
        }

        /** Closes it without a word to Simperium, which has asked for another one. */
        fun abandon() {
            if (retire()) connection?.close()
        }

        @Synchronized
        fun resumeWait() {
            if (heartbeatSentAt != null && !isDelivering) startWait()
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
            silentSince = SystemClock.uptimeMillis()
            startWait()
        }

        private fun startWait() {
            isLastCheck = false
            trafficAtStart = traffic()
            trafficBefore = trafficAtStart
            // Without the bytes, a large message on a slow line can't be told from a lost connection.
            limitMillis = if (trafficBefore == null) maxOf(replyMillis, UNCOUNTED_REPLY_MILLIS) else replyMillis
            waitEndsAt = SystemClock.uptimeMillis() + limitMillis
            scheduleWaitStep()
        }

        // In steps of the shortest wait, in each of which the transfer has to go on.
        private fun scheduleWaitStep() {
            handler.removeCallbacks(unanswered)
            handler.postDelayed(unanswered, minOf(REPLY_MILLIS, waitEndsAt - SystemClock.uptimeMillis()))
        }

        private fun onWaitStep() {
            synchronized(this) {
                if (this !== current || heartbeatSentAt == null || isDelivering || !isWanted()) return

                val now = traffic()
                val isOver = SystemClock.uptimeMillis() >= waitEndsAt
                // A step shows a fast transfer at once, the whole wait a slow one.
                if (isTransfer(now, trafficBefore, STEP_RECEIVED, STEP_SENT) ||
                    isOver && isTransfer(now, trafficAtStart, WAIT_RECEIVED, WAIT_SENT)
                ) {
                    startWait()
                    return
                }
                trafficBefore = now
                if (!isOver) {
                    scheduleWaitStep()
                    return
                }
                // The reply can be there and not read yet, as the socket's thread may have stood still. Or the
                // heartbeat only just left, from a main thread that was busy. So one more look, a moment later.
                if (!isLastCheck) {
                    isLastCheck = true
                    handler.postDelayed(unanswered, LAST_CHECK_MILLIS)
                    return
                }
                // A connection that is only slow gets longer the next time, so that it isn't dropped again and again.
                replyMillis = minOf(limitMillis * 2, MAX_REPLY_MILLIS)
            }

            log("Heartbeat unanswered, reconnecting")
            giveUp()
        }

        // More has to have been sent than received, as a lost connection still sends what it has in hand, now and then
        // again. And what only leaves stops counting at some point: Simperium repeats a change for as long as it has no
        // answer. That is late enough for a large change on a slow line.
        private fun isTransfer(now: Traffic?, before: Traffic?, received: Long, sent: Long): Boolean {
            if (now == null || before == null) return false
            val isStillUploading = SystemClock.uptimeMillis() - silentSince < MAX_SENDING_MILLIS
            return now.received - before.received >= received || isStillUploading && now.sent - before.sent >= sent
        }

        // Only the answer to a heartbeat ends the wait. Simperium may never see another message, when
        // BackgroundWrites holds it back, and then sends no other heartbeat.
        @Synchronized
        private fun startDelivery(message: String) {
            isDelivering = true
            val sentAt = heartbeatSentAt ?: return
            if (!message.startsWith(HEARTBEAT_PREFIX)) {
                handler.removeCallbacks(unanswered)
                return
            }
            val isInTime = SystemClock.uptimeMillis() - sentAt <= REPLY_MILLIS
            // Without the bytes, one answer in time says nothing about how long a large message takes.
            if (isInTime && trafficBefore != null) replyMillis = REPLY_MILLIS
            stopWaiting()
        }

        // After a message the wait for an answer starts again, also for a heartbeat that was sent during its delivery.
        @Synchronized
        private fun endDelivery() {
            isDelivering = false
            if (heartbeatSentAt == null) return
            silentSince = SystemClock.uptimeMillis()
            startWait()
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
        const val UNCOUNTED_REPLY_MILLIS = 30_000L
        const val MAX_REPLY_MILLIS = 160_000L
        const val LAST_CHECK_MILLIS = 1_000L
        const val STEP_RECEIVED = 16 * 1024L
        const val STEP_SENT = 32 * 1024L
        const val WAIT_RECEIVED = 32 * 1024L
        const val WAIT_SENT = 64 * 1024L
        const val MAX_SENDING_MILLIS = 30 * 60_000L
        const val NETWORK_SETTLE_MILLIS = 500L
        const val HOLD_MILLIS = 3_000L
        const val MAX_HOLD_MILLIS = 30_000L
    }
}
