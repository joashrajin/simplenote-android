package com.automattic.simplenote

import android.content.Context
import android.content.SharedPreferences
import com.automattic.simplenote.models.Account
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Tag
import com.simperium.Simperium
import com.simperium.client.Bucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atMost
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.util.Calendar
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Callable
import java.util.concurrent.Delayed
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pins [SyncTimes]: the seeded sync times, the unsynced-key tracking fed by the local queue, which
 * bucket callbacks stamp, drop, or ignore a key and what each tells the listeners, plus the
 * persistence round trip [SimperiumBuckets] wires onto it (the sync_time preferences, one Long of
 * epoch millis per note key).
 */
class SyncTimesTest {
    private val bucket = mock<Bucket<Note>>()

    @Test
    fun seededTimesAreReturnedAndLaterChangesToTheSeedAreIgnored() {
        val seededTime = calendarAt(1_000L)
        val seed = hashMapOf(KEY to seededTime)
        val syncTimes = SyncTimes<Note>(seed)

        seed.remove(KEY)
        seed[OTHER_KEY] = calendarAt(2_000L)

        assertEquals(seededTime.timeInMillis, syncTimes.getLastSyncTime(KEY)?.timeInMillis)
        assertNull(syncTimes.getLastSyncTime(OTHER_KEY))
    }

    @Test
    fun unknownKeysHaveNoSyncTimeAndReadAsSynced() {
        val syncTimes = SyncTimes<Note>(emptyMap())

        assertNull(syncTimes.getLastSyncTime(KEY))
        assertTrue(syncTimes.isSynced(KEY))
    }

    @Test
    fun emptyingTheBucketForgetsItsUnsyncedKeysAndSyncTimes() {
        val syncTimes = SyncTimes<Note>(hashMapOf(KEY to calendarAt(1_000L)))
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))

        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.RESET, null)

        assertTrue(syncTimes.getUnsyncedKeys().isEmpty())
        assertNull(syncTimes.getLastSyncTime(KEY))
    }

    @Test
    fun aKeyQueuedBeforeALogoutIsNotCountedWhenTheQueueReportsItAgain() {
        val syncTimes = SyncTimes<Note>(emptyMap())
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))
        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.RESET, null)

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY, OTHER_KEY))

        assertEquals(setOf(OTHER_KEY), syncTimes.getUnsyncedKeys())
    }

    @Test
    fun aSecondResetKeepsTheKeysOfTheFirstLeftOut() {
        val syncTimes = SyncTimes<Note>(emptyMap())
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))
        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.RESET, null)
        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.RESET, null)

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))

        assertTrue(syncTimes.isSynced(KEY))
    }

    @Test
    fun savingAKeyQueuedBeforeALogoutCountsItAgain() {
        val syncTimes = syncTimesAfterALogoutWithAQueuedKey()
        // The queue is reported before the save is.
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))
        val listener = RecordingListener()
        syncTimes.addListener(listener)

        syncTimes.bucketListener.onSaveObject(bucket, Note(KEY))

        assertEquals(setOf(KEY), syncTimes.getUnsyncedKeys())
        assertEquals(listOf("update $KEY null false"), listener.events)
    }

    @Test
    fun deletingAKeyQueuedBeforeALogoutCountsItsUnsentDelete() {
        val syncTimes = syncTimesAfterALogoutWithAQueuedKey()
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))

        syncTimes.bucketListener.onDeleteObject(bucket, Note(KEY))

        assertFalse(syncTimes.isSynced(KEY))
    }

    @Test
    fun aKeyThatArrivesAgainAfterALogoutIsCounted() {
        listOf(Bucket.ChangeType.INSERT, Bucket.ChangeType.MODIFY).forEach { type ->
            val syncTimes = syncTimesAfterALogoutWithAQueuedKey()

            syncTimes.bucketListener.onNetworkChange(bucket, type, KEY)
            syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))

            assertFalse("$type", syncTimes.isSynced(KEY))
        }
    }

    @Test
    fun syncObjectStampsTheCurrentTimeAndNotifiesAnUpdate() {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val listener = RecordingListener()
        syncTimes.addListener(listener)

        val before = System.currentTimeMillis()
        syncTimes.bucketListener.onSyncObject(bucket, KEY)
        val after = System.currentTimeMillis()

        val stamped = syncTimes.getLastSyncTime(KEY)!!.timeInMillis
        assertTrue(stamped in before..after)
        assertEquals(listOf("update $KEY $stamped true"), listener.events)
    }

    @Test
    fun networkInsertAndModifyStampTheCurrentTimeAndNotifyAnUpdate() {
        listOf(Bucket.ChangeType.INSERT, Bucket.ChangeType.MODIFY).forEach { type ->
            val syncTimes = SyncTimes<Note>(hashMapOf(KEY to calendarAt(1_000L)))
            val listener = RecordingListener()
            syncTimes.addListener(listener)

            val before = System.currentTimeMillis()
            syncTimes.bucketListener.onNetworkChange(bucket, type, KEY)

            val stamped = syncTimes.getLastSyncTime(KEY)!!.timeInMillis
            assertTrue("$type", stamped >= before)
            assertEquals("$type", listOf("update $KEY $stamped true"), listener.events)
        }
    }

    @Test
    fun networkRemoveDropsTheTimeAndNotifiesARemoval() {
        val syncTimes = SyncTimes<Note>(hashMapOf(KEY to calendarAt(1_000L), OTHER_KEY to calendarAt(2_000L)))
        val listener = RecordingListener()
        syncTimes.addListener(listener)

        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, KEY)

        assertNull(syncTimes.getLastSyncTime(KEY))
        assertEquals(2_000L, syncTimes.getLastSyncTime(OTHER_KEY)!!.timeInMillis)
        assertEquals(listOf("remove $KEY"), listener.events)
    }

    @Test
    fun networkChangeWithoutAnEntityIdIsIgnored() {
        val syncTimes = SyncTimes<Note>(hashMapOf(KEY to calendarAt(1_000L)))
        val listener = RecordingListener()
        syncTimes.addListener(listener)

        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, null)
        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.MODIFY, null)

        assertEquals(1_000L, syncTimes.getLastSyncTime(KEY)!!.timeInMillis)
        assertNull(syncTimes.getLastSyncTime(null))
        assertEquals(emptyList<String>(), listener.events)
    }

    @Test
    fun deleteObjectDropsTheObjectsTimeAndNotifiesARemoval() {
        val syncTimes = SyncTimes<Note>(hashMapOf(KEY to calendarAt(1_000L)))
        val listener = RecordingListener()
        syncTimes.addListener(listener)

        syncTimes.bucketListener.onDeleteObject(bucket, Note(KEY))

        assertNull(syncTimes.getLastSyncTime(KEY))
        assertEquals(listOf("remove $KEY"), listener.events)
    }

    @Test
    fun saveAndBeforeUpdateCallbacksChangeNothing() {
        val syncTimes = SyncTimes<Note>(hashMapOf(KEY to calendarAt(1_000L)))
        val listener = RecordingListener()
        syncTimes.addListener(listener)

        syncTimes.bucketListener.onSaveObject(bucket, Note(KEY))
        syncTimes.bucketListener.onBeforeUpdateObject(bucket, Note(KEY))

        assertEquals(1_000L, syncTimes.getLastSyncTime(KEY)!!.timeInMillis)
        assertTrue(syncTimes.isSynced(KEY))
        assertEquals(emptyList<String>(), listener.events)
    }

    @Test
    fun localQueueChangeNotifiesOnlyKeysWhoseSyncedStateFlipped() {
        val syncTimes = SyncTimes<Note>(hashMapOf(KEY to calendarAt(1_000L)))
        val listener = RecordingListener()
        syncTimes.addListener(listener)

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY, OTHER_KEY))

        assertFalse(syncTimes.isSynced(KEY))
        assertFalse(syncTimes.isSynced(OTHER_KEY))
        assertEquals(setOf("update $KEY 1000 false", "update $OTHER_KEY null false"), listener.events.toSet())
        assertEquals(2, listener.events.size)

        listener.events.clear()
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(OTHER_KEY, THIRD_KEY))

        assertTrue(syncTimes.isSynced(KEY))
        assertFalse(syncTimes.isSynced(OTHER_KEY))
        assertFalse(syncTimes.isSynced(THIRD_KEY))
        assertEquals(setOf("update $KEY 1000 true", "update $THIRD_KEY null false"), listener.events.toSet())
        assertEquals(2, listener.events.size)

        listener.events.clear()
        syncTimes.bucketListener.onLocalQueueChange(bucket, emptySet())

        assertTrue(syncTimes.isSynced(OTHER_KEY))
        assertTrue(syncTimes.isSynced(THIRD_KEY))
        assertEquals(setOf("update $OTHER_KEY null true", "update $THIRD_KEY null true"), listener.events.toSet())
        assertEquals(2, listener.events.size)
    }

    @Test
    fun localQueueChangeDoesNotStampSyncTimes() {
        val syncTimes = SyncTimes<Note>(emptyMap())

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))
        syncTimes.bucketListener.onLocalQueueChange(bucket, emptySet())

        assertNull(syncTimes.getLastSyncTime(KEY))
    }

    @Test
    fun everyDistinctListenerIsNotifiedOnceUntilRemoved() {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val first = RecordingListener()
        val second = RecordingListener()
        syncTimes.addListener(first)
        syncTimes.addListener(first)
        syncTimes.addListener(second)

        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, KEY)

        assertEquals(listOf("remove $KEY"), first.events)
        assertEquals(listOf("remove $KEY"), second.events)

        syncTimes.removeListener(first)
        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, OTHER_KEY)

        assertEquals(listOf("remove $KEY"), first.events)
        assertEquals(listOf("remove $KEY", "remove $OTHER_KEY"), second.events)
    }

    @Test
    fun bucketListenerIsOneStableInstance() {
        val syncTimes = SyncTimes<Note>(emptyMap())

        assertSame(syncTimes.bucketListener, syncTimes.bucketListener)
    }

    @Test
    fun simperiumBucketsRestoresPersistedSyncTimesFromTheSyncTimePreferences() {
        val persistence = Persistence(mapOf(KEY to 1_000L, OTHER_KEY to 2_000L))

        val buckets = persistence.buckets()
        buckets.awaitSyncTimesLoad()
        val syncTimes = buckets.noteSyncTimes

        verify(persistence.context).getSharedPreferences(Simplenote.SYNC_TIME_PREFERENCES, Context.MODE_PRIVATE)
        assertEquals("sync_time", Simplenote.SYNC_TIME_PREFERENCES)
        assertEquals(1_000L, syncTimes.getLastSyncTime(KEY)!!.timeInMillis)
        assertEquals(2_000L, syncTimes.getLastSyncTime(OTHER_KEY)!!.timeInMillis)
    }

    @Test
    fun simperiumBucketsWritesNothingForTheRestoredKeys() {
        val persistence = Persistence(mapOf(KEY to 1_000L))
        val buckets = persistence.buckets { setOf(KEY) }
        buckets.awaitSyncTimesLoad()
        val syncTimes = buckets.noteSyncTimes

        assertFalse(syncTimes.isSynced(KEY))
        buckets.flushSyncTimesAndAwait()
        verify(persistence.preferences, never()).edit()

        syncTimes.bucketListener.onSyncObject(bucket, KEY)
        buckets.flushSyncTimesAndAwait()
        verify(persistence.editor).putLong(KEY, syncTimes.getLastSyncTime(KEY)!!.timeInMillis)
    }

    @Test
    fun aKeyRemovedElsewhereStaysGoneWhenTheQueueReportsItAgain() {
        val syncTimes = SyncTimes<Note>(emptyMap())
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))
        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, KEY)

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY, OTHER_KEY))
        assertEquals(setOf(OTHER_KEY), syncTimes.getUnsyncedKeys())

        // Saved here again. The queue is reported before the save is, so the save alone counts it.
        val listener = RecordingListener()
        syncTimes.addListener(listener)
        syncTimes.bucketListener.onSaveObject(bucket, Note(KEY))
        assertEquals(setOf(KEY, OTHER_KEY), syncTimes.getUnsyncedKeys())
        assertEquals(listOf("update $KEY null false"), listener.events)
    }

    @Test
    fun savingARemovedKeyDoesNotCountAChangeTheQueueHasSinceDropped() {
        val syncTimes = SyncTimes<Note>(emptyMap())
        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, KEY)

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))
        syncTimes.bucketListener.onLocalQueueChange(bucket, emptySet())
        syncTimes.bucketListener.onSaveObject(bucket, Note(KEY))

        assertTrue(syncTimes.isSynced(KEY))
    }

    @Test
    fun deletingAnObjectHereKeepsItsUnsentDeleteCounted() {
        val syncTimes = SyncTimes<Note>(emptyMap())
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))

        syncTimes.bucketListener.onDeleteObject(bucket, Note(KEY))

        assertFalse(syncTimes.isSynced(KEY))
    }

    @Test
    fun simperiumBucketsPersistsEachStampAsEpochMillisUnderTheNoteKey() {
        val persistence = Persistence(emptyMap())
        val buckets = persistence.buckets()
        val syncTimes = buckets.noteSyncTimes

        syncTimes.bucketListener.onSyncObject(bucket, KEY)
        buckets.flushSyncTimesAndAwait()

        verify(persistence.editor).putLong(KEY, syncTimes.getLastSyncTime(KEY)!!.timeInMillis)
        verify(persistence.editor).commit()
    }

    @Test
    fun simperiumBucketsDeletesThePersistedTimeOnRemoval() {
        val persistence = Persistence(mapOf(KEY to 1_000L))
        val buckets = persistence.buckets()
        buckets.awaitSyncTimesLoad()
        val syncTimes = buckets.noteSyncTimes

        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, KEY)
        buckets.flushSyncTimesAndAwait()

        verify(persistence.editor).remove(KEY)
        verify(persistence.editor).commit()
    }

    @Test
    fun simperiumBucketsPersistsNothingForAnUnsyncedKeyWithoutATime() {
        val persistence = Persistence(emptyMap())
        val buckets = persistence.buckets()
        val syncTimes = buckets.noteSyncTimes

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))
        buckets.flushSyncTimesAndAwait()

        verify(persistence.preferences, never()).edit()
        verifyNoInteractions(persistence.editor)
    }

    @Test
    fun simperiumBucketsDoesNotWriteWhenOnlySyncedStateFlips() {
        val persistence = Persistence(mapOf(KEY to 1_000L))
        val buckets = persistence.buckets()
        buckets.awaitSyncTimesLoad()
        val syncTimes = buckets.noteSyncTimes
        val listener = RecordingListener()
        syncTimes.addListener(listener)

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))
        buckets.flushSyncTimesAndAwait()

        assertEquals(listOf("update $KEY 1000 false"), listener.events)
        verify(persistence.preferences, never()).edit()
        verifyNoInteractions(persistence.editor)
    }

    @Test
    fun simperiumBucketsConstructionDoesNotReadPreferencesOnCallingThread() {
        val executor = ManualScheduledExecutor()
        val persistence = Persistence(mapOf(KEY to 1_000L, OTHER_KEY to 2_000L))

        val buckets = persistence.buckets(executor = executor)

        verify(persistence.preferences, never()).all
        verify(persistence.context, never()).getSharedPreferences(any(), any())
        assertNull(buckets.noteSyncTimes.getLastSyncTime(KEY))

        executor.runImmediateTasks()

        verify(persistence.context).getSharedPreferences(Simplenote.SYNC_TIME_PREFERENCES, Context.MODE_PRIVATE)
        verify(persistence.preferences).all
        assertEquals(1_000L, buckets.noteSyncTimes.getLastSyncTime(KEY)!!.timeInMillis)
        assertEquals(2_000L, buckets.noteSyncTimes.getLastSyncTime(OTHER_KEY)!!.timeInMillis)
    }

    @Test
    fun liveUpdateAndRemovalBeforeAsyncLoadCompletesWinOverLoadedSnapshot() {
        val executor = ManualScheduledExecutor()
        val persistence = Persistence(mapOf(KEY to 1_000L, OTHER_KEY to 2_000L, THIRD_KEY to 3_000L))
        val buckets = persistence.buckets(executor = executor)
        val syncTimes = buckets.noteSyncTimes

        // Live events arrive before background load completes.
        syncTimes.bucketListener.onSyncObject(bucket, KEY)
        val liveTimestamp = syncTimes.getLastSyncTime(KEY)!!.timeInMillis
        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, OTHER_KEY)

        // Now complete the async load.
        executor.runImmediateTasks()

        assertEquals(liveTimestamp, syncTimes.getLastSyncTime(KEY)!!.timeInMillis)
        assertNull(syncTimes.getLastSyncTime(OTHER_KEY))
        assertEquals(3_000L, syncTimes.getLastSyncTime(THIRD_KEY)!!.timeInMillis)
    }

    @Test
    fun liveResetBeforeAsyncLoadCompletesDiscardsLoadedSnapshot() {
        val executor = ManualScheduledExecutor()
        val persistence = Persistence(mapOf(KEY to 1_000L, OTHER_KEY to 2_000L))
        val buckets = persistence.buckets(executor = executor)

        buckets.noteSyncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.RESET, null)
        executor.runImmediateTasks()

        assertNull(buckets.noteSyncTimes.getLastSyncTime(KEY))
        assertNull(buckets.noteSyncTimes.getLastSyncTime(OTHER_KEY))
    }

    @Test
    fun resetDiscardsBufferedPendingWritesWithoutWritingStaleKeys() {
        val executor = ManualScheduledExecutor()
        val persistence = Persistence(mapOf(KEY to 1_000L))
        val buckets = persistence.buckets(executor = executor)
        executor.runImmediateTasks()

        buckets.noteSyncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY))
        buckets.noteSyncTimes.bucketListener.onSyncObject(bucket, OTHER_KEY)
        buckets.noteSyncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.RESET, null)

        buckets.flushSyncTimes()
        executor.runAllPendingTasks()

        assertNull(buckets.noteSyncTimes.getLastSyncTime(KEY))
        assertNull(buckets.noteSyncTimes.getLastSyncTime(OTHER_KEY))
        verify(persistence.preferences, never()).edit()
        verifyNoInteractions(persistence.editor)
    }

    @Test
    fun bulkSyncCoalescesThousandUpdatesIntoConstantBatchedCommits() {
        val executor = ManualScheduledExecutor()
        val persistence = Persistence(emptyMap())
        val editCount = AtomicInteger(0)
        val commitCount = AtomicInteger(0)
        whenever(persistence.preferences.edit()).thenAnswer {
            editCount.incrementAndGet()
            persistence.editor
        }
        whenever(persistence.editor.commit()).thenAnswer {
            commitCount.incrementAndGet()
            true
        }

        val buckets = persistence.buckets(
            executor = executor,
            debounceMillis = 500L,
            maxBatchSize = 500,
        )
        executor.runImmediateTasks()

        val syncTimes = buckets.noteSyncTimes
        for (i in 0 until 1_000) {
            val key = "note-$i"
            if (i % 2 == 0) {
                syncTimes.bucketListener.onSyncObject(bucket, key)
            } else {
                syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.MODIFY, key)
            }
        }
        executor.runAllPendingTasks()

        // 1,000 updates must coalesce into O(1) commits (1-2 batches), never O(N) per-note writes.
        assertTrue("Expected O(1) edit calls, got ${editCount.get()}", editCount.get() in 1..2)
        assertEquals(editCount.get(), commitCount.get())
        verify(persistence.editor, times(1_000)).putLong(any(), any())
        verify(persistence.editor, atMost(2)).commit()
    }

    @Test
    fun flushSyncTimesPersistsBufferedWritesImmediately() {
        val executor = ManualScheduledExecutor()
        val persistence = Persistence(emptyMap())
        val buckets = persistence.buckets(executor = executor, debounceMillis = 60_000L, maxBatchSize = 500)
        executor.runImmediateTasks()

        buckets.noteSyncTimes.bucketListener.onSyncObject(bucket, KEY)
        verify(persistence.preferences, never()).edit()

        buckets.flushSyncTimes()
        executor.runImmediateTasks()

        verify(persistence.editor).putLong(KEY, buckets.noteSyncTimes.getLastSyncTime(KEY)!!.timeInMillis)
        verify(persistence.editor).commit()
    }

    @Test
    fun batchListenerReceivesOneCallbackPerLocalQueueChangeAndNoneWhenUnchanged() {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val batches = mutableListOf<Set<String?>>()
        var perKeyUpdates = 0
        syncTimes.addListener(
            object : SyncTimes.SyncTimeListener {
                override fun onRemove(entityId: String?) = Unit

                override fun onUpdate(entityId: String?, lastSyncTime: Calendar?, isSynced: Boolean) {
                    perKeyUpdates++
                }

                override fun onQueueUpdate(changedEntityIds: Set<String?>, syncTimes: SyncTimes<*>) {
                    batches += changedEntityIds.toSet()
                }
            },
        )

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY, OTHER_KEY))
        assertEquals(listOf(setOf<String?>(KEY, OTHER_KEY)), batches)
        assertEquals(0, perKeyUpdates)

        // Identical queue produces no callback.
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(KEY, OTHER_KEY))
        assertEquals(1, batches.size)

        // Logout RESET notifies batch listener once with all cleared keys.
        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.RESET, null)
        assertEquals(
            listOf(setOf<String?>(KEY, OTHER_KEY), setOf<String?>(KEY, OTHER_KEY)),
            batches,
        )
        assertEquals(0, perKeyUpdates)
    }

    private fun syncTimesAfterALogoutWithAQueuedKey() = SyncTimes<Note>(emptyMap()).apply {
        bucketListener.onLocalQueueChange(bucket, setOf(KEY))
        bucketListener.onNetworkChange(bucket, Bucket.ChangeType.RESET, null)
    }

    private class RecordingListener : SyncTimes.SyncTimeListener {
        val events = mutableListOf<String>()

        override fun onRemove(entityId: String?) {
            events += "remove $entityId"
        }

        override fun onUpdate(entityId: String?, lastSyncTime: Calendar?, isSynced: Boolean) {
            events += "update $entityId ${lastSyncTime?.timeInMillis} $isSynced"
        }
    }

    private class Persistence(stored: Map<String, Long>) {
        val editor = mock<SharedPreferences.Editor>()
        val preferences = mock<SharedPreferences> {
            on { all } doReturn stored
            on { edit() } doReturn editor
        }
        val context = mock<Context> {
            on { getSharedPreferences(any(), any()) } doReturn preferences
        }

        init {
            whenever(editor.putLong(anyOrNull(), any())).thenReturn(editor)
            whenever(editor.remove(anyOrNull())).thenReturn(editor)
            whenever(editor.commit()).thenReturn(true)
        }

        fun buckets(
            executor: ScheduledExecutorService? = null,
            debounceMillis: Long = SimperiumBuckets.DEFAULT_FLUSH_DEBOUNCE_MILLIS,
            maxBatchSize: Int = SimperiumBuckets.DEFAULT_MAX_BATCH_SIZE,
            restoredKeys: (String) -> Set<String> = { emptySet() },
        ): SimperiumBuckets {
            val simperium = mock<Simperium> {
                on { bucket(any<Note.Schema>()) } doReturn mock()
                on { bucket(any<Tag.Schema>()) } doReturn mock()
                on { bucket(any<Preferences.Schema>()) } doReturn mock()
                on { bucket(any<Account.Schema>()) } doReturn mock()
            }
            return if (executor == null) {
                SimperiumBuckets(context, simperium, restoredKeys)
            } else {
                SimperiumBuckets(
                    context = context,
                    simperium = simperium,
                    restoredKeys = restoredKeys,
                    persistenceExecutor = executor,
                    ownsExecutor = false,
                    debounceMillis = debounceMillis,
                    maxBatchSize = maxBatchSize,
                )
            }
        }
    }

    private class ManualScheduledExecutor : AbstractExecutorService(), ScheduledExecutorService {
        private val immediateQueue = ArrayDeque<Runnable>()
        private val scheduledQueue = ArrayDeque<ManualScheduledFuture>()
        private var shutdown = false

        fun runImmediateTasks() {
            while (immediateQueue.isNotEmpty()) {
                immediateQueue.removeFirst().run()
            }
        }

        fun runAllPendingTasks() {
            while (immediateQueue.isNotEmpty() || scheduledQueue.isNotEmpty()) {
                runImmediateTasks()
                while (scheduledQueue.isNotEmpty()) {
                    val future = scheduledQueue.removeFirst()
                    if (!future.isCancelled) {
                        future.run()
                    }
                }
            }
        }

        override fun execute(command: Runnable) {
            immediateQueue.addLast(command)
        }

        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            val future = ManualScheduledFuture(command)
            scheduledQueue.addLast(future)
            return future
        }

        override fun <V : Any?> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> {
            throw UnsupportedOperationException()
        }

        override fun scheduleAtFixedRate(
            command: Runnable,
            initialDelay: Long,
            period: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = throw UnsupportedOperationException()

        override fun scheduleWithFixedDelay(
            command: Runnable,
            initialDelay: Long,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = throw UnsupportedOperationException()

        override fun shutdown() {
            shutdown = true
        }

        override fun shutdownNow(): MutableList<Runnable> {
            shutdown = true
            return mutableListOf()
        }

        override fun isShutdown(): Boolean = shutdown

        override fun isTerminated(): Boolean = shutdown

        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true

        private class ManualScheduledFuture(runnable: Runnable) :
            FutureTask<Unit>(runnable, Unit),
            ScheduledFuture<Unit> {
            override fun getDelay(unit: TimeUnit): Long = 0L

            override fun compareTo(other: Delayed): Int = 0
        }
    }

    private fun calendarAt(timeInMillis: Long): Calendar = Calendar.getInstance().apply {
        this.timeInMillis = timeInMillis
    }

    private companion object {
        const val KEY = "note-1"
        const val OTHER_KEY = "note-2"
        const val THIRD_KEY = "note-3"
    }
}
