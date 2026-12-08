package com.automattic.simplenote.utils

import androidx.annotation.VisibleForTesting
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Deque
import java.util.LinkedHashMap
import java.util.Locale

object AppLog {
    private const val LOG_MAX = 100
    private val LOCK = Any()
    private val mHeaders: MutableMap<Type, HeaderProvider> = LinkedHashMap()
    private val mQueue: Deque<String> = ArrayDeque(LOG_MAX)

    enum class Type {
        ACCOUNT,
        ACTION,
        AUTH,
        DEVICE,
        LAYOUT,
        NETWORK,
        SCREEN,
        SYNC,
        IMPORT,
        EDITOR
    }

    fun interface HeaderProvider {
        fun get(): String
    }

    // Headers hold per-process context (device and account blocks) that must survive rotation,
    // so shared diagnostics keep their context after the 100-entry window turns over.
    @JvmStatic
    fun addHeader(type: Type, message: String) {
        addHeader(type, HeaderProvider { message })
    }

    @JvmStatic
    fun addHeader(type: Type, provider: HeaderProvider) {
        synchronized(LOCK) {
            mHeaders[type] = provider
        }
    }

    @JvmStatic
    fun add(type: Type, message: String) {
        val log = if (type == Type.ACCOUNT || type == Type.DEVICE) {
            message + "\n"
        } else {
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            "$timestamp - $type: $message\n"
        }

        synchronized(LOCK) {
            if (mQueue.size == LOG_MAX) {
                mQueue.removeFirst()
            }
            mQueue.addLast(log)
        }
    }

    @JvmStatic
    fun get(): String {
        val headers: Map<Type, HeaderProvider>
        val entries: List<String>

        synchronized(LOCK) {
            headers = LinkedHashMap(mHeaders)
            entries = ArrayList(mQueue)
        }

        val queue = StringBuilder()
        for (provider in headers.values) {
            try {
                queue.append(provider.get()).append("\n")
            } catch (ignored: RuntimeException) {
                // Keep queued diagnostics available if dynamic context cannot be read.
            }
        }

        for (entry in entries) {
            queue.append(entry)
        }

        return queue.toString()
    }

    @VisibleForTesting
    @JvmStatic
    internal fun clearForTesting() {
        synchronized(LOCK) {
            mHeaders.clear()
            mQueue.clear()
        }
    }
}
