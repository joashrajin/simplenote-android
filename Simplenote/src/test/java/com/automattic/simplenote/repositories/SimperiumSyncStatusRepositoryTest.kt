package com.automattic.simplenote.repositories

import com.automattic.simplenote.SyncTimes
import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import java.util.Calendar

@OptIn(ExperimentalCoroutinesApi::class)
class SimperiumSyncStatusRepositoryTest {
    private val bucket = mock<Bucket<Note>>()

    @Test
    fun initialOnlineAndSyncedStateDoesNotShowBanner() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = repoScope,
            debounceMillis = 2_000L,
            clockMillis = repoScope.testScheduler::currentTime,
        )

        repoScope.runCurrent()

        val state = repository.syncState.value
        assertEquals(SyncConnectionState.ONLINE, state.connectionState)
        assertTrue(state.isOnline)
        assertEquals(0, state.pendingCount)
        assertFalse(state.shouldShowBanner)
    }

    @Test
    fun briefNetworkDropUnderDebounceWindowDoesNotFlickerOffline() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        var onNetworkChanged: ((Boolean) -> Unit)? = null
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = { callback -> onNetworkChanged = callback },
            scope = repoScope,
            debounceMillis = 2_000L,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        repoScope.runCurrent()

        onNetworkChanged!!.invoke(false)
        repoScope.advanceTimeBy(1_500L)
        repoScope.runCurrent()

        assertTrue(repository.syncState.value.isOnline)
        assertFalse(repository.syncState.value.shouldShowBanner)

        // Network returns before the 2s debounce expires.
        onNetworkChanged!!.invoke(true)
        repoScope.advanceTimeBy(2_500L)
        repoScope.runCurrent()

        assertTrue(repository.syncState.value.isOnline)
        assertEquals(SyncConnectionState.ONLINE, repository.syncState.value.connectionState)
        assertFalse(repository.syncState.value.shouldShowBanner)
    }

    @Test
    fun sustainedNetworkLossTransitionsToOfflineAfterTwoSecondsAndRecovers() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        var onNetworkChanged: ((Boolean) -> Unit)? = null
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = { callback -> onNetworkChanged = callback },
            scope = repoScope,
            debounceMillis = 2_000L,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        repoScope.runCurrent()

        onNetworkChanged!!.invoke(false)
        repoScope.advanceTimeBy(1_999L)
        repoScope.runCurrent()
        assertTrue(repository.syncState.value.isOnline)

        repoScope.advanceTimeBy(1L)
        repoScope.runCurrent()
        assertFalse(repository.syncState.value.isOnline)
        assertEquals(SyncConnectionState.OFFLINE, repository.syncState.value.connectionState)
        assertTrue(repository.syncState.value.shouldShowBanner)

        onNetworkChanged!!.invoke(true)
        repoScope.advanceTimeBy(2_000L)
        repoScope.runCurrent()
        assertTrue(repository.syncState.value.isOnline)
        assertEquals(SyncConnectionState.ONLINE, repository.syncState.value.connectionState)
        assertFalse(repository.syncState.value.shouldShowBanner)
    }

    @Test
    fun aSaveThatReachesTheServerQuicklyShowsNothing() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = repoScope,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        val states = mutableListOf<NoteSyncState>()
        val collectJob = launch { repository.observeNoteSyncState("note-1").collect { states += it } }
        repoScope.runCurrent()

        repeat(3) {
            syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("note-1"))
            repoScope.advanceTimeBy(1_000L)
            repoScope.runCurrent()

            assertEquals(SyncConnectionState.ONLINE, repository.syncState.value.connectionState)
            assertFalse(repository.syncState.value.shouldShowBanner)

            syncTimes.bucketListener.onLocalQueueChange(bucket, emptySet())
            repoScope.runCurrent()
        }
        runCurrent()

        assertFalse(states.any { it.isSyncing })
        collectJob.cancel()
    }

    @Test
    fun aChangeThatWaitsIsCalledSyncing() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = repoScope,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        val states = mutableListOf<NoteSyncState>()
        val collectJob = launch { repository.observeNoteSyncState("note-1").collect { states += it } }
        repoScope.runCurrent()

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("note-1"))
        repoScope.advanceTimeBy(SimperiumSyncStatusRepository.SYNCING_DELAY_MILLIS)
        repoScope.runCurrent()
        runCurrent()

        assertEquals(SyncConnectionState.SYNCING, repository.syncState.value.connectionState)
        assertTrue(states.last().isSyncing)
        collectJob.cancel()
    }

    @Test
    fun localQueueChangesUpdatePendingCountImmediatelyWithoutWaitingForDebounce() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = repoScope,
            debounceMillis = 2_000L,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        repoScope.runCurrent()

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("note-1", "note-2"))
        repoScope.runCurrent()
        assertEquals(2, repository.syncState.value.pendingCount)
        repoScope.advanceTimeBy(SimperiumSyncStatusRepository.SYNCING_DELAY_MILLIS)
        repoScope.runCurrent()

        val syncingState = repository.syncState.value
        assertEquals(SyncConnectionState.SYNCING, syncingState.connectionState)
        assertEquals(2, syncingState.pendingCount)
        assertEquals(setOf("note-1", "note-2"), syncingState.unsyncedNoteKeys)
        assertTrue(syncingState.shouldShowBanner)
        assertFalse(repository.isNoteSynced("note-1"))

        syncTimes.bucketListener.onLocalQueueChange(bucket, emptySet())
        repoScope.runCurrent()

        val syncedState = repository.syncState.value
        assertEquals(SyncConnectionState.ONLINE, syncedState.connectionState)
        assertEquals(0, syncedState.pendingCount)
        assertFalse(syncedState.shouldShowBanner)
        assertTrue(repository.isNoteSynced("note-1"))
    }

    @Test
    fun observeNoteSyncStateEmitsLiveQueueAndTimestampUpdates() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = repoScope,
            debounceMillis = 2_000L,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        repoScope.runCurrent()

        val emissions = mutableListOf<NoteSyncState>()
        val collectJob = launch {
            repository.observeNoteSyncState("note-1").collect { emissions += it }
        }
        runCurrent()

        val initial = repository.observeNoteSyncState("note-1").first()
        assertTrue(initial.isSynced)
        assertNull(initial.lastSyncTime)
        assertTrue(initial.isOnline)

        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("note-1"))
        repoScope.runCurrent()
        runCurrent()
        assertFalse(emissions.last().isSynced)

        syncTimes.bucketListener.onLocalQueueChange(bucket, emptySet())
        syncTimes.bucketListener.onSyncObject(bucket, "note-1")
        repoScope.runCurrent()
        runCurrent()

        val finalState = emissions.last()
        assertTrue(finalState.isSynced)
        assertNotNull(finalState.lastSyncTime)

        collectJob.cancel()
    }

    @Test
    fun aRemovalFromElsewhereStopsCountingTheDroppedChange() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = repoScope,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("n1"))
        repoScope.runCurrent()

        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, "n1")
        repoScope.runCurrent()

        assertEquals(0, repository.syncState.value.pendingCount)
        repository.close()
    }

    @Test
    fun aNoteIsMarkedOnceItHasWaitedAndAtOnceWhileOffline() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        var onNetworkChanged: ((Boolean) -> Unit)? = null
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = { onNetworkChanged = it },
            scope = repoScope,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        fun marked() = repository.syncState.value.markedNoteKeys
        fun pass(millis: Long) {
            repoScope.advanceTimeBy(millis)
            repoScope.runCurrent()
        }
        fun queue(vararg keys: String) {
            syncTimes.bucketListener.onLocalQueueChange(bucket, keys.toSet())
            repoScope.runCurrent()
        }
        repoScope.runCurrent()

        queue("slow")
        pass(1_000L)
        queue("slow", "quick")
        assertEquals(emptySet<String>(), marked())
        pass(500L)
        assertEquals(setOf("slow"), marked())

        // "quick" syncs and is edited again, so it waits from the start.
        queue("slow")
        pass(1_000L)
        queue("slow", "quick")
        pass(1_000L)
        assertEquals(setOf("slow"), marked())
        pass(500L)
        assertEquals(setOf("slow", "quick"), marked())

        onNetworkChanged!!.invoke(false)
        pass(2_000L)
        queue("slow", "quick", "new")
        assertEquals(setOf("slow", "quick", "new"), marked())

        val restarted = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = false,
            registerNetworkCallback = null,
            scope = repoScope,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        assertEquals(setOf("slow", "quick", "new"), restarted.syncState.value.markedNoteKeys)
    }

    @Test
    fun observeNoteSyncStateEmitsTimestampWhenAsyncLoadCompletes() = runTest {
        val syncTimes = SyncTimes<Note>(awaitingAsyncLoad = true)
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = repoScope,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        val emissions = mutableListOf<NoteSyncState>()
        val collectJob = launch {
            repository.observeNoteSyncState("note-1").collect { emissions += it }
        }
        repoScope.runCurrent()
        runCurrent()

        assertNull(emissions.last().lastSyncTime)

        syncTimes.mergeLoadedSyncTimes(mapOf("note-1" to 42_000L))
        repoScope.runCurrent()
        runCurrent()

        assertEquals(42_000L, emissions.last().lastSyncTime?.timeInMillis)
        collectJob.cancel()
        repository.close()
    }

    @Test
    fun batchOfOneThousandUnsyncedKeysMarksAllInOneCoalescedTransitionAndReadsOnce() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = repoScope,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        val states = mutableListOf<SyncStatusState>()
        val collectJob = launch { repository.syncState.collect { states += it } }
        repoScope.runCurrent()
        runCurrent()

        val keys = (1..1_000).map { "note-$it" }.toSet()
        syncTimes.bucketListener.onLocalQueueChange(bucket, keys)
        repoScope.runCurrent()
        runCurrent()

        assertEquals(1L, repository.syncTimeReadCount)
        assertEquals(emptySet<String>(), repository.syncState.value.markedNoteKeys)

        val emissionsBeforeDelay = states.size
        repoScope.advanceTimeBy(SimperiumSyncStatusRepository.SYNCING_DELAY_MILLIS - 1L)
        repoScope.runCurrent()
        runCurrent()
        assertEquals(emptySet<String>(), repository.syncState.value.markedNoteKeys)
        assertEquals(emissionsBeforeDelay, states.size)

        repoScope.advanceTimeBy(1L)
        repoScope.runCurrent()
        runCurrent()

        val finalState = repository.syncState.value
        assertEquals(SyncConnectionState.SYNCING, finalState.connectionState)
        assertEquals(keys, finalState.markedNoteKeys)
        assertEquals(1, states.size - emissionsBeforeDelay)

        // Clearing all 1,000 keys in one batch also triggers a single readSyncTimes() call.
        syncTimes.bucketListener.onLocalQueueChange(bucket, emptySet())
        repoScope.runCurrent()
        runCurrent()
        assertEquals(2L, repository.syncTimeReadCount)
        assertEquals(emptySet<String>(), repository.syncState.value.markedNoteKeys)

        collectJob.cancel()
        repository.close()
    }

    @Test
    fun staggeredArrivalsMarkEachGroupAtExactDeadlineAndRemovedKeysResetTimer() = runTest {
        val syncTimes = SyncTimes<Note>(emptyMap())
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = repoScope,
            clockMillis = repoScope.testScheduler::currentTime,
        )
        fun marked() = repository.syncState.value.markedNoteKeys
        fun pass(millis: Long) {
            repoScope.advanceTimeBy(millis)
            repoScope.runCurrent()
        }
        fun queue(keys: Set<String>) {
            syncTimes.bucketListener.onLocalQueueChange(bucket, keys)
            repoScope.runCurrent()
        }
        repoScope.runCurrent()

        val group1 = setOf("g1-a", "g1-b")
        val group2 = setOf("g2-a", "g2-b")
        val group3 = setOf("g3-a", "g3-b")

        // t = 0 ms: enqueue group 1
        queue(group1)
        assertEquals(emptySet<String>(), marked())

        // t = 500 ms: enqueue group 2 alongside group 1
        pass(500L)
        queue(group1 + group2)
        assertEquals(emptySet<String>(), marked())

        // t = 1,000 ms: enqueue group 3 alongside groups 1 and 2
        pass(500L)
        queue(group1 + group2 + group3)
        assertEquals(emptySet<String>(), marked())

        // t = 1,499 ms: nothing marked yet
        pass(499L)
        assertEquals(emptySet<String>(), marked())

        // t = 1,500 ms: group 1 marked
        pass(1L)
        assertEquals(group1, marked())

        // Remove g2-b before its 2,000 ms deadline and remove g1-b after it was marked
        queue(setOf("g1-a", "g2-a") + group3)
        assertEquals(setOf("g1-a"), marked())

        // t = 1,999 ms: group 2 not marked yet
        pass(499L)
        assertEquals(setOf("g1-a"), marked())

        // t = 2,000 ms: remaining group 2 key (g2-a) marked; re-queue g2-b and g1-b for a fresh 1,500 ms wait
        pass(1L)
        assertEquals(setOf("g1-a", "g2-a"), marked())
        queue(setOf("g1-a", "g2-a", "g2-b", "g1-b") + group3)
        assertEquals(setOf("g1-a", "g2-a"), marked())

        // t = 2,500 ms: group 3 marked, but re-queued g1-b and g2-b must still wait until 3,500 ms
        pass(500L)
        assertEquals(setOf("g1-a", "g2-a") + group3, marked())

        // t = 3,499 ms: re-queued keys still not marked
        pass(999L)
        assertEquals(setOf("g1-a", "g2-a") + group3, marked())

        // t = 3,500 ms: re-queued g1-b and g2-b marked together
        pass(1L)
        assertEquals(group1 + group2 + group3, marked())

        repository.close()
    }

    @Test
    fun thousandKeyBurstReducesEmissionsReadCallsAndRuntimeComparedToBaseline() = runTest {
        val batchSize = 100
        val batchCount = 10
        val allKeys = (1..(batchSize * batchCount)).map { "note-$it" }

        // Baseline: per-key Job map + per-key onUpdate fanout
        var baselineEmissions = 0
        var baselineReadCalls = 0
        var baselineJobsSpawned = 0
        val baselineStartNanos = System.nanoTime()
        run {
            val baselineSyncTimes = SyncTimes<Note>(emptyMap())
            val baselineUnsynced = MutableStateFlow<Set<String>>(emptySet())
            baselineSyncTimes.addListener(
                object : SyncTimes.SyncTimeListener {
                    override fun onRemove(entityId: String?) {
                        baselineReadCalls++
                        baselineUnsynced.value = baselineSyncTimes.getUnsyncedKeys()
                    }

                    override fun onUpdate(entityId: String?, lastSyncTime: Calendar?, isSynced: Boolean) {
                        baselineReadCalls++
                        baselineUnsynced.value = baselineSyncTimes.getUnsyncedKeys()
                    }
                },
            )
            val baselineScope = TestScope(StandardTestDispatcher())
            val baselineSlowKeys: Flow<Set<String>> = channelFlow {
                val waits = LinkedHashMap<String, Job>()
                baselineUnsynced.collectLatest { currentKeys ->
                    waits.keys.retainAll(currentKeys)
                    currentKeys.forEach { key ->
                        waits.getOrPut(key) {
                            baselineJobsSpawned++
                            launch { delay(SimperiumSyncStatusRepository.SYNCING_DELAY_MILLIS) }
                        }
                    }
                    do {
                        val next = waits.values.firstOrNull { !it.isCompleted }
                        send(waits.filterValues { it.isCompleted }.keys.toSet())
                        next?.join()
                    } while (next != null)
                }
            }
            val collectJob = baselineScope.launch { baselineSlowKeys.collect { baselineEmissions++ } }
            baselineScope.runCurrent()

            val accumulated = LinkedHashSet<String>()
            repeat(batchCount) { batchIndex ->
                val start = batchIndex * batchSize
                accumulated.addAll(allKeys.subList(start, start + batchSize))
                baselineSyncTimes.bucketListener.onLocalQueueChange(bucket, accumulated.toSet())
                baselineScope.runCurrent()
                baselineScope.advanceTimeBy(10L)
                baselineScope.runCurrent()
            }
            baselineScope.advanceTimeBy(SimperiumSyncStatusRepository.SYNCING_DELAY_MILLIS)
            baselineScope.runCurrent()

            collectJob.cancel()
        }
        val baselineElapsedNanos = System.nanoTime() - baselineStartNanos

        // Patched: single-coroutine deadline loop + batched onQueueUpdate
        var patchedEmissions = 0
        val patchedSyncTimes = SyncTimes<Note>(emptyMap())
        val patchedScope = TestScope(StandardTestDispatcher())
        val patchedStartNanos = System.nanoTime()
        val patchedRepo = SimperiumSyncStatusRepository(
            noteSyncTimes = patchedSyncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = patchedScope,
            clockMillis = patchedScope.testScheduler::currentTime,
        )
        val collectJob = patchedScope.launch { patchedRepo.slowNoteKeys.collect { patchedEmissions++ } }
        patchedScope.runCurrent()

        val accumulated = LinkedHashSet<String>()
        repeat(batchCount) { batchIndex ->
            val start = batchIndex * batchSize
            accumulated.addAll(allKeys.subList(start, start + batchSize))
            patchedSyncTimes.bucketListener.onLocalQueueChange(bucket, accumulated.toSet())
            patchedScope.runCurrent()
            patchedScope.advanceTimeBy(10L)
            patchedScope.runCurrent()
        }
        patchedScope.advanceTimeBy(SimperiumSyncStatusRepository.SYNCING_DELAY_MILLIS)
        patchedScope.runCurrent()

        val patchedReadCalls = patchedRepo.syncTimeReadCount
        val patchedElapsedNanos = System.nanoTime() - patchedStartNanos
        assertEquals(allKeys.toSet(), patchedRepo.syncState.value.markedNoteKeys)

        collectJob.cancel()
        patchedRepo.close()

        assertEquals(1_000, baselineJobsSpawned)
        assertEquals(1_000, baselineReadCalls)
        assertEquals(batchCount.toLong(), patchedReadCalls)
        assertEquals(batchCount + 1, patchedEmissions)
        assertTrue(
            "Expected patched slowNoteKeys emissions ($patchedEmissions) to be fewer than baseline ($baselineEmissions)",
            patchedEmissions < baselineEmissions,
        )
        assertTrue(
            "Expected patched runtime (${patchedElapsedNanos}ns) to be faster than baseline (${baselineElapsedNanos}ns)",
            patchedElapsedNanos < baselineElapsedNanos,
        )
    }
}
