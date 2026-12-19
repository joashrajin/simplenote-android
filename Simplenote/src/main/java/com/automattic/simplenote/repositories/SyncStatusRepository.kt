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
) {
    val pendingCount: Int
        get() = unsyncedNoteKeys.size

    val shouldShowBanner: Boolean
        get() = !isOnline || unsyncedNoteKeys.isNotEmpty()
}

data class NoteSyncState(
    val noteKey: String,
    val isSynced: Boolean,
    val lastSyncTime: Calendar?,
    val isOnline: Boolean,
)

interface SyncStatusRepository {
    val syncState: StateFlow<SyncStatusState>

    fun observeNoteSyncState(noteKey: String): Flow<NoteSyncState>

    fun isNoteSynced(noteKey: String?): Boolean

    fun onHeartbeatReceived()

    fun onHeartbeatStopped()
}
