package com.automattic.simplenote.networking

import android.net.TrafficStats
import android.os.Process

/** Bytes that the app has received and sent since the device started. */
data class Traffic(val received: Long, val sent: Long) {
    /**
     * Whether something is being transferred. It takes more sent than received, because a connection that is lost still
     * sends what it has in hand, now and then again.
     */
    fun hasMovedSince(before: Traffic) =
        received - before.received >= MOVED_RECEIVED || sent - before.sent >= MOVED_SENT

    companion object {
        private const val MOVED_RECEIVED = 16 * 1024L
        private const val MOVED_SENT = 32 * 1024L

        /** Null where Android doesn't count them. */
        fun own(): Traffic? {
            val received = TrafficStats.getUidRxBytes(Process.myUid())
            val sent = TrafficStats.getUidTxBytes(Process.myUid())
            val unsupported = TrafficStats.UNSUPPORTED.toLong()
            return if (received == unsupported || sent == unsupported) null else Traffic(received, sent)
        }
    }
}
