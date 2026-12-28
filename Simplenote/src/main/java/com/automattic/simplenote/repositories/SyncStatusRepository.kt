package com.automattic.simplenote.repositories

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.util.Calendar

enum class SyncConnectionState {
    ONLINE,
    SYNCING,
    OFFLINE,
}

data class SyncStatusState(
    val connectionState: SyncConnectionState = SyncConnectionState.ONLINE,
    val isOnline: Boolean = true,
    val unsyncedNoteKeys: Set<String> = emptySet(),
    /** The unsynced notes to mark: all of them offline, otherwise those that have waited as long as the banner does. */
    val markedNoteKeys: Set<String> = emptySet(),
    /** False without an account: nothing is ever sent, so there is no status to show. */
    val isSyncExpected: Boolean = true,
) {
    val pendingCount: Int
        get() = unsyncedNoteKeys.size

    val shouldShowBanner: Boolean
        get() = connectionState != SyncConnectionState.ONLINE
}

data class NoteSyncState(
    val noteKey: String,
    val isSynced: Boolean,
    val lastSyncTime: Calendar?,
    val isOnline: Boolean,
    /** Unsynced for long enough to be worth saying. */
    val isSyncing: Boolean = false,
    /** False without an account, as in [SyncStatusState]. */
    val isSyncExpected: Boolean = true,
    /** The note's newest save isn't stored on this device, so it can't count as synced. */
    val isNotSaved: Boolean = false,
)

interface SyncStatusRepository {
    val syncState: StateFlow<SyncStatusState>

    fun observeNoteSyncState(noteKey: String): Flow<NoteSyncState>

    fun isNoteSynced(noteKey: String?): Boolean
}
