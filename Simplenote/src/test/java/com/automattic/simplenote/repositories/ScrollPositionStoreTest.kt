package com.automattic.simplenote.repositories

import android.content.SharedPreferences
import com.automattic.simplenote.di.DataModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.inject.Singleton

class ScrollPositionStoreTest {

    @Test
    fun recording100ScrollUpdatesWritesZeroTimesDuringScrollAndOnceAfterIdleTimeout() {
        val prefs = CountingSharedPreferences()
        val scheduler = FakeFlushScheduler()
        val store = SharedPreferencesScrollPositionStore(
            preferencesProvider = { prefs },
            scheduler = scheduler,
        )

        for (frame in 1..100) {
            store.record("note-1", frame * 12)
        }

        assertEquals(0, prefs.editCount)
        assertEquals(0, prefs.applyCount)
        assertEquals(0, prefs.commitCount)
        assertEquals(1200, store.get("note-1"))
        assertEquals(SharedPreferencesScrollPositionStore.IDLE_FLUSH_DELAY_MS, scheduler.lastDelayMs)
        assertNotNull(scheduler.pendingAction)

        scheduler.runPending()

        assertEquals(1, prefs.editCount)
        assertEquals(1, prefs.applyCount)
        assertEquals(0, prefs.commitCount)
        assertEquals(1200, prefs.getInt("note-1", 0))
    }

    @Test
    fun flushWritesDirtyEntriesOnceAndCancelsPendingIdleFlush() {
        val prefs = CountingSharedPreferences()
        val scheduler = FakeFlushScheduler()
        val store = SharedPreferencesScrollPositionStore(
            preferencesProvider = { prefs },
            scheduler = scheduler,
        )

        store.record("note-1", 320)
        store.record("note-2", 640)
        assertNotNull(scheduler.pendingAction)

        store.flush()

        assertEquals(null, scheduler.pendingAction)
        assertEquals(1, prefs.editCount)
        assertEquals(1, prefs.applyCount)
        assertEquals(320, prefs.getInt("note-1", 0))
        assertEquals(640, prefs.getInt("note-2", 0))

        // Subsequent flush without new scroll updates does not write again.
        store.flush()
        assertEquals(1, prefs.editCount)
        assertEquals(1, prefs.applyCount)
    }

    @Test
    fun readingSavedOffsetInvokesZeroSharedPreferencesEdits() {
        val prefs = CountingSharedPreferences(mutableMapOf("note-1" to 480))
        val scheduler = FakeFlushScheduler()
        val store = SharedPreferencesScrollPositionStore(
            preferencesProvider = { prefs },
            scheduler = scheduler,
        )

        assertEquals(480, store.get("note-1"))
        assertEquals(0, store.get("missing-note"))
        assertEquals(0, prefs.editCount)
        assertEquals(0, prefs.applyCount)
        assertEquals(null, scheduler.pendingAction)
    }

    @Test
    fun recording600DistinctKeysAndFlushingCapsAt500RetainingMostRecentlyAccessed() {
        val prefs = CountingSharedPreferences()
        val scheduler = FakeFlushScheduler()
        val store = SharedPreferencesScrollPositionStore(
            preferencesProvider = { prefs },
            scheduler = scheduler,
        )

        for (i in 1..450) {
            store.record("note-$i", i * 10)
        }
        // Access note-1 so it becomes most-recently-used and must survive eviction.
        assertEquals(10, store.get("note-1"))

        for (i in 451..600) {
            store.record("note-$i", i * 10)
        }

        assertEquals(0, prefs.editCount)
        store.flush()

        assertEquals(1, prefs.editCount)
        assertEquals(1, prefs.applyCount)
        assertEquals(SharedPreferencesScrollPositionStore.MAX_ENTRIES, prefs.all.size)
        assertEquals(SharedPreferencesScrollPositionStore.MAX_ENTRIES, store.cachedSize())
        assertTrue("Recently accessed note-1 must be retained", prefs.contains("note-1"))
        assertEquals(10, prefs.getInt("note-1", 0))
        assertFalse("Least-recently-used note-2 must be evicted", prefs.contains("note-2"))
        assertFalse("Least-recently-used note-101 must be evicted", prefs.contains("note-101"))
        assertTrue("Most recent note-600 must be retained", prefs.contains("note-600"))
        assertEquals(6000, prefs.getInt("note-600", 0))
    }

    @Test
    fun preExistingKeysAboveCapAreTrimmedTo500OnFlushWithoutWritingOnRead() {
        val initial = LinkedHashMap<String, Any>()
        for (i in 1..550) {
            initial["legacy-$i"] = i
        }
        val prefs = CountingSharedPreferences(initial)
        val scheduler = FakeFlushScheduler()
        val store = SharedPreferencesScrollPositionStore(
            preferencesProvider = { prefs },
            scheduler = scheduler,
        )

        // Reading must not trigger any writes.
        assertEquals(550, store.get("legacy-550"))
        assertEquals(0, prefs.editCount)

        // Flushing trims the 50 excess persisted keys in a single batch.
        store.flush()
        assertEquals(1, prefs.editCount)
        assertEquals(1, prefs.applyCount)
        assertEquals(SharedPreferencesScrollPositionStore.MAX_ENTRIES, prefs.all.size)
        assertTrue(prefs.contains("legacy-550"))
    }

    @Test
    fun removeDeletesKeyFromMemoryImmediatelyAndFromPreferencesOnFlush() {
        val prefs = CountingSharedPreferences(mutableMapOf("note-1" to 250, "note-2" to 500))
        val scheduler = FakeFlushScheduler()
        val store = SharedPreferencesScrollPositionStore(
            preferencesProvider = { prefs },
            scheduler = scheduler,
        )

        store.remove("note-1")

        assertEquals(0, store.get("note-1"))
        assertEquals(500, store.get("note-2"))
        assertEquals(0, prefs.editCount)

        store.flush()

        assertEquals(1, prefs.editCount)
        assertEquals(1, prefs.applyCount)
        assertFalse(prefs.contains("note-1"))
        assertEquals(500, prefs.getInt("note-2", 0))
    }

    @Test
    fun clearCancelsPendingFlushAndClearsBothMemoryAndPreferences() {
        val prefs = CountingSharedPreferences(mutableMapOf("persisted" to 100))
        val scheduler = FakeFlushScheduler()
        val store = SharedPreferencesScrollPositionStore(
            preferencesProvider = { prefs },
            scheduler = scheduler,
        )

        store.record("dirty", 300)
        assertNotNull(scheduler.pendingAction)

        store.clear()

        assertEquals(null, scheduler.pendingAction)
        assertEquals(0, store.get("persisted"))
        assertEquals(0, store.get("dirty"))
        assertEquals(0, store.cachedSize())
        assertTrue(prefs.all.isEmpty())
        assertEquals(1, prefs.clearCount)
        assertEquals(1, prefs.applyCount)
        assertEquals(0, prefs.commitCount)
    }

    @Test
    fun benchmarkScrollGestureWriteCountDropsFromPerFrameToOneBatchedWrite() {
        val frameCount = 100

        // Baseline: legacy per-frame SharedPreferences.edit().putInt(...).apply()
        val legacyPrefs = CountingSharedPreferences()
        for (frame in 1..frameCount) {
            legacyPrefs.edit().putInt("long-note", frame * 16).apply()
        }

        // Optimized: ScrollPositionStore with idle flush
        val storePrefs = CountingSharedPreferences()
        val scheduler = FakeFlushScheduler()
        val store = SharedPreferencesScrollPositionStore(
            preferencesProvider = { storePrefs },
            scheduler = scheduler,
        )
        for (frame in 1..frameCount) {
            store.record("long-note", frame * 16)
        }
        assertEquals(0, storePrefs.applyCount)
        scheduler.runPending()

        assertEquals(frameCount, legacyPrefs.applyCount)
        assertEquals(1, storePrefs.applyCount)
        assertEquals(legacyPrefs.getInt("long-note", 0), storePrefs.getInt("long-note", 0))
    }

    @Test
    fun dataModuleBindsScrollPositionStoreAsSingleton() {
        val method = DataModule::class.java.getDeclaredMethod(
            "bindsScrollPositionStore",
            SharedPreferencesScrollPositionStore::class.java,
        )
        assertNotNull(
            "DataModule.bindsScrollPositionStore must be @Singleton",
            method.getAnnotation(Singleton::class.java),
        )
    }

    private class FakeFlushScheduler : ScrollFlushScheduler {
        var lastDelayMs: Long? = null
        var pendingAction: Runnable? = null

        override fun schedule(delayMs: Long, action: Runnable) {
            lastDelayMs = delayMs
            pendingAction = action
        }

        override fun cancel(action: Runnable) {
            if (pendingAction === action) {
                pendingAction = null
            }
        }

        fun runPending() {
            val action = pendingAction
            pendingAction = null
            action?.run()
        }
    }

    internal class CountingSharedPreferences(
        private val data: MutableMap<String, Any> = LinkedHashMap(),
    ) : SharedPreferences {
        var editCount = 0
            private set
        var applyCount = 0
            private set
        var commitCount = 0
            private set
        var clearCount = 0
            private set

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun edit(): SharedPreferences.Editor {
            editCount++
            return CountingEditor()
        }

        private inner class CountingEditor : SharedPreferences.Editor {
            private var shouldClear = false
            private val puts = LinkedHashMap<String, Any?>()
            private val removes = LinkedHashSet<String>()

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) puts[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) {
                    removes.remove(key)
                    puts[key] = value
                }
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    puts.remove(key)
                    removes.add(key)
                }
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearCount++
                shouldClear = true
                puts.clear()
                removes.clear()
            }

            override fun commit(): Boolean {
                commitCount++
                applyChanges()
                return true
            }

            override fun apply() {
                applyCount++
                applyChanges()
            }

            private fun applyChanges() {
                if (shouldClear) {
                    data.clear()
                }
                for (key in removes) {
                    data.remove(key)
                }
                for ((key, value) in puts) {
                    if (value == null) {
                        data.remove(key)
                    } else {
                        data[key] = value
                    }
                }
            }
        }
    }
}
