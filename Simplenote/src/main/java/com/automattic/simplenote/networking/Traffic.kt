package com.automattic.simplenote.networking

import android.net.TrafficStats
import android.os.Process

/** Bytes that the app has received and sent since the device started. */
data class Traffic(val received: Long, val sent: Long) {
    companion object {
        /** Null where Android doesn't count them. */
        fun own(): Traffic? {
            val received = TrafficStats.getUidRxBytes(Process.myUid())
            val sent = TrafficStats.getUidTxBytes(Process.myUid())
            val unsupported = TrafficStats.UNSUPPORTED.toLong()
            return if (received == unsupported || sent == unsupported) null else Traffic(received, sent)
        }
    }
}
