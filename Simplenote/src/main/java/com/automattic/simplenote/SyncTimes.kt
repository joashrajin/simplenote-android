package com.automattic.simplenote

import android.util.Log
import com.simperium.client.Bucket
import com.simperium.client.Syncable
import java.util.Calendar

class SyncTimes<T : Syncable>(syncTimes: Map<String, Calendar>) {
    private val lastSyncTimes = HashMap<String?, Calendar>()
    private val unsyncedKeys = HashSet<String?>()
    // Removed elsewhere. Simperium keeps a sent change of one and reports it with its queue. Guarded by unsyncedKeys.
    private val removedKeys = HashSet<String?>()
    // Queued before a logout. Simperium's reset keeps them in memory and reports them again. Guarded by unsyncedKeys.
    private val leftoverKeys = HashSet<String?>()
    private var reportedKeys: Set<String?> = emptySet()
    private val listeners = HashSet<SyncTimeListener>()

    init {
        lastSyncTimes.putAll(syncTimes)
    }

    fun getLastSyncTime(key: String?): Calendar? = lastSyncTimes[key]

    fun isSynced(key: String?): Boolean = synchronized(unsyncedKeys) {
        !unsyncedKeys.contains(key)
    }

    fun getUnsyncedKeys(): Set<String> = synchronized(unsyncedKeys) {
        unsyncedKeys.filterNotNull().toSet()
    }

    fun addListener(listener: SyncTimeListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: SyncTimeListener) {
        listeners.remove(listener)
    }

    private fun notifyUpdate(entityId: String?) {
        for (listener in listeners) {
            listener.onUpdate(entityId, getLastSyncTime(entityId), isSynced(entityId))
        }
    }

    private fun notifyQueueUpdate(changedEntityIds: Set<String?>) {
        if (changedEntityIds.isEmpty()) return
        for (listener in listeners) {
            listener.onQueueUpdate(changedEntityIds, this)
        }
    }

    private fun notifyRemove(entityId: String?) {
        for (listener in listeners) {
            listener.onRemove(entityId)
        }
    }

    private fun updateSyncTime(entityId: String?) {
        val now = Calendar.getInstance()
        lastSyncTimes[entityId] = now

        Log.d(TAG, "updateSyncTime: $entityId (${now.time})")
    }

    @JvmField
    var bucketListener: Bucket.Listener<T> = object : Bucket.Listener<T> {
        override fun onBeforeUpdateObject(bucket: Bucket<T>?, syncable: T?) {
        }

        override fun onDeleteObject(bucket: Bucket<T>?, syncable: T) {
            // Its deletion is queued, and reported, just before this.
            val isBack = synchronized(unsyncedKeys) {
                leftoverKeys.remove(syncable.simperiumKey) && count(syncable.simperiumKey)
            }
            if (isBack) notifyUpdate(syncable.simperiumKey)
            lastSyncTimes.remove(syncable.simperiumKey)
            notifyRemove(syncable.simperiumKey)
        }

        override fun onLocalQueueChange(bucket: Bucket<T>?, entityIds: Set<String?>) {
            val changed = HashSet<String?>()

            synchronized(unsyncedKeys) {
                reportedKeys = entityIds.toHashSet()
                val queued = entityIds - removedKeys - leftoverKeys
                for (entityId in unsyncedKeys) {
                    if (!queued.contains(entityId)) {
                        changed.add(entityId)
                    }
                }

                for (entityId in queued) {
                    if (!unsyncedKeys.contains(entityId)) {
                        changed.add(entityId)
                    }
                }

                unsyncedKeys.clear()
                unsyncedKeys.addAll(queued)
            }

            if (changed.isNotEmpty()) {
                Log.d(TAG, "updateIsSynced: ${changed.size} keys changed")
                notifyQueueUpdate(changed)
            }
        }

        override fun onNetworkChange(bucket: Bucket<T>?, type: Bucket.ChangeType?, entityId: String?) {
            // A logout empties the bucket and its queue.
            if (type == Bucket.ChangeType.RESET) {
                synchronized(unsyncedKeys) {
                    leftoverKeys.addAll(reportedKeys)
                    removedKeys.clear()
                }
                onLocalQueueChange(bucket, emptySet())
                lastSyncTimes.clear()
                return
            }

            if (entityId == null) {
                return
            }

            if (type == Bucket.ChangeType.REMOVE) {
                lastSyncTimes.remove(entityId)
                // Simperium drops a removed entity's unsent changes without reporting its queue.
                synchronized(unsyncedKeys) {
                    unsyncedKeys.remove(entityId)
                    removedKeys.add(entityId)
                }
                notifyRemove(entityId)
            } else {
                synchronized(unsyncedKeys) {
                    removedKeys.remove(entityId)
                    leftoverKeys.remove(entityId)
                }
                updateSyncTime(entityId)
                notifyUpdate(entityId)
            }
        }

        override fun onSaveObject(bucket: Bucket<T>?, syncable: T?) {
            val key = syncable?.simperiumKey ?: return
            // Saved here again after its removal or a logout.
            val isBack = synchronized(unsyncedKeys) {
                val wasRemoved = removedKeys.remove(key)
                val wasLeftover = leftoverKeys.remove(key)
                (wasRemoved || wasLeftover) && count(key)
            }
            if (isBack) notifyUpdate(key)
        }

        override fun onSyncObject(bucket: Bucket<T>?, noteId: String?) {
            updateSyncTime(noteId)
            notifyUpdate(noteId)
        }
    }

    // The queue was reported just before the callback, and may have dropped the key since. Holds unsyncedKeys' lock.
    private fun count(key: String?): Boolean = key in reportedKeys && unsyncedKeys.add(key)

    interface SyncTimeListener {
        fun onRemove(entityId: String?)
        fun onUpdate(entityId: String?, lastSyncTime: Calendar?, isSynced: Boolean)
        fun onQueueUpdate(changedEntityIds: Set<String?>, syncTimes: SyncTimes<*>) {
            for (entityId in changedEntityIds) {
                onUpdate(entityId, syncTimes.getLastSyncTime(entityId), syncTimes.isSynced(entityId))
            }
        }
    }

    companion object {
        private val TAG: String = SyncTimes::class.java.simpleName
    }
}
