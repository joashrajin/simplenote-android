package com.automattic.simplenote.repositories

import com.automattic.simplenote.SyncTimes
import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
        val repository = SimperiumSyncStatusRepository(syncTimes, true, null, repoScope)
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
        val repository = SimperiumSyncStatusRepository(syncTimes, true, null, repoScope)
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
        val repository = SimperiumSyncStatusRepository(syncTimes, true, null, repoScope)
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
        val repository = SimperiumSyncStatusRepository(syncTimes, true, { onNetworkChanged = it }, repoScope)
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

        val restarted = SimperiumSyncStatusRepository(syncTimes, false, null, repoScope)
        assertEquals(setOf("slow", "quick", "new"), restarted.syncState.value.markedNoteKeys)
    }

    @Test
    fun observeNoteSyncStateEmitsTimestampWhenAsyncLoadCompletes() = runTest {
        val syncTimes = SyncTimes<Note>(awaitingAsyncLoad = true)
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repository = SimperiumSyncStatusRepository(syncTimes, true, null, repoScope)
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
}
