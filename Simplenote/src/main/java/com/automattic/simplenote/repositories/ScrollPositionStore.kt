package com.automattic.simplenote.repositories

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.Simplenote.Companion.SCROLL_POSITION_PREFERENCES
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

interface ScrollPositionStore {
    fun get(key: String): Int
    fun record(key: String, scrollY: Int)
    fun flush()
    fun remove(key: String)
    fun clear()
}

internal object NoOpScrollPositionStore : ScrollPositionStore {
    override fun get(key: String): Int = 0
    override fun record(key: String, scrollY: Int) = Unit
    override fun flush() = Unit
    override fun remove(key: String) = Unit
    override fun clear() = Unit
}

internal interface ScrollFlushScheduler {
    fun schedule(delayMs: Long, action: Runnable)
    fun cancel(action: Runnable)
}

internal class MainLooperFlushScheduler : ScrollFlushScheduler {
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    override fun schedule(delayMs: Long, action: Runnable) {
        handler.removeCallbacks(action)
        handler.postDelayed(action, delayMs)
    }

    override fun cancel(action: Runnable) {
        handler.removeCallbacks(action)
    }
}

class SharedPreferencesScrollPositionStore internal constructor(
    private val preferencesProvider: () -> SharedPreferences,
    private val maxEntries: Int = MAX_ENTRIES,
    private val idleFlushDelayMs: Long = IDLE_FLUSH_DELAY_MS,
    private val scheduler: ScrollFlushScheduler = MainLooperFlushScheduler(),
) : ScrollPositionStore {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        preferencesProvider = {
            context.getSharedPreferences(SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE)
        }
    )

    private val lock = Any()
    private val cache = LinkedHashMap<String, Int>(INITIAL_CAPACITY, LOAD_FACTOR, true)
    private val persistedKeys = HashSet<String>()
    private val dirtyKeys = LinkedHashSet<String>()
    private val removedKeys = LinkedHashSet<String>()
    private var loaded = false

    private val idleFlushRunnable = Runnable { flush() }

    override fun get(key: String): Int = synchronized(lock) {
        ensureLoadedLocked()
        cache[key] ?: 0
    }

    override fun record(key: String, scrollY: Int) {
        var shouldScheduleFlush = false
        synchronized(lock) {
            ensureLoadedLocked()
            val existing = cache[key]
            if (existing == scrollY && key !in removedKeys && key in persistedKeys) {
                return
            }
            cache[key] = scrollY
            removedKeys.remove(key)
            dirtyKeys.add(key)
            evictOverflowLocked()
            shouldScheduleFlush = dirtyKeys.isNotEmpty() || removedKeys.isNotEmpty()
        }
        if (shouldScheduleFlush) {
            scheduler.schedule(idleFlushDelayMs, idleFlushRunnable)
        }
    }

    override fun flush() {
        scheduler.cancel(idleFlushRunnable)

        val updates: Map<String, Int>
        val removals: Set<String>
        synchronized(lock) {
            if (!loaded && dirtyKeys.isEmpty() && removedKeys.isEmpty()) {
                return
            }
            evictOverflowLocked()
            if (dirtyKeys.isEmpty() && removedKeys.isEmpty()) {
                return
            }

            updates = LinkedHashMap(dirtyKeys.size)
            for (key in dirtyKeys) {
                cache[key]?.let { value ->
                    updates[key] = value
                }
            }
            removals = LinkedHashSet(removedKeys)

            dirtyKeys.clear()
            removedKeys.clear()
            persistedKeys.addAll(updates.keys)
            persistedKeys.removeAll(removals)
        }

        if (updates.isEmpty() && removals.isEmpty()) {
            return
        }

        val editor = preferencesProvider().edit()
        for ((key, value) in updates) {
            editor.putInt(key, value)
        }
        for (key in removals) {
            editor.remove(key)
        }
        editor.apply()
    }

    override fun remove(key: String) {
        var shouldScheduleFlush = false
        synchronized(lock) {
            ensureLoadedLocked()
            cache.remove(key)
            dirtyKeys.remove(key)
            if (key in persistedKeys) {
                removedKeys.add(key)
                shouldScheduleFlush = true
            }
        }
        if (shouldScheduleFlush) {
            scheduler.schedule(idleFlushDelayMs, idleFlushRunnable)
        }
    }

    override fun clear() {
        scheduler.cancel(idleFlushRunnable)
        synchronized(lock) {
            cache.clear()
            persistedKeys.clear()
            dirtyKeys.clear()
            removedKeys.clear()
            loaded = true
        }
        preferencesProvider().edit().clear().apply()
    }

    @VisibleForTesting
    internal fun cachedSize(): Int = synchronized(lock) { cache.size }

    private fun ensureLoadedLocked() {
        if (loaded) {
            return
        }
        loaded = true
        val allEntries = preferencesProvider().all
        for ((key, value) in allEntries) {
            if (value is Int) {
                cache[key] = value
                persistedKeys.add(key)
            }
        }
        evictOverflowLocked()
    }

    private fun evictOverflowLocked() {
        val iterator = cache.entries.iterator()
        while (cache.size > maxEntries && iterator.hasNext()) {
            val evictedKey = iterator.next().key
            iterator.remove()
            dirtyKeys.remove(evictedKey)
            if (evictedKey in persistedKeys) {
                removedKeys.add(evictedKey)
            }
        }
    }

    companion object {
        const val MAX_ENTRIES = 500
        const val IDLE_FLUSH_DELAY_MS = 500L
        private const val INITIAL_CAPACITY = 16
        private const val LOAD_FACTOR = 0.75f
    }
}
