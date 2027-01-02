package com.simperium.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.networking.Traffic
import com.automattic.simplenote.networking.WatchedWebSocketManager
import com.simperium.android.WebSocketManager.ConnectionProvider
import com.simperium.client.Bucket
import com.simperium.client.Channel
import java.util.concurrent.ConcurrentHashMap

/**
 * An [AndroidClient] whose queue of changes goes through [guardQueue], and its sockets through [guardSockets]. It is in
 * Simperium's package because the provider of the sockets is private to it.
 */
class GuardedAndroidClient(
    context: Context,
    private val guardQueue: (Channel.Serializer) -> Channel.Serializer,
    private val guardSockets: (ConnectionProvider) -> ConnectionProvider,
) : AndroidClient(context) {
    private val restoredKeys = ConcurrentHashMap<String, Set<String>>()

    /** What opens the sockets instead of Simperium's own, from before the buckets are built. */
    @VisibleForTesting
    var sockets: ConnectionProvider? = null

    /** Counts what the app transfers, from before the buckets are built. */
    @VisibleForTesting
    var traffic: () -> Traffic? = Traffic::own

    /** Where the buckets are stored. */
    val database: SQLiteDatabase get() = mDatabase

    /** The keys with changes that hadn't reached the server when the bucket [bucketName] was built. */
    fun restoredKeys(bucketName: String): Set<String> = restoredKeys[bucketName].orEmpty()

    override fun buildStorageProvider(): PersistentStore =
        IncrementalPersistentStore(mDatabase, { IncrementalPersistentStore.fingerprint(mContext) })
            .also { DatabaseMaintenance.stubIndexesIfEmpty(mDatabase) }

    // As in AndroidClient, apart from the guards and a manager that gets a lost connection back.
    override fun buildChannelProvider(appId: String?): WebSocketManager = WatchedWebSocketManager(
        mExecutor,
        appId,
        mSessionId,
        guardQueue(ResettableQueue()),
        sockets ?: AsyncWebSocketProvider(appId, mSessionId, mHttpClient),
        guardSockets,
        mContext,
        traffic,
    )

    private inner class ResettableQueue : QueueSerializer(mDatabase) {
        // What was stored and not queued is queued first, so that it is restored like any other change.
        override fun restore(bucket: Bucket<*>): Channel.SerializedQueue {
            if (bucket.name == Note.BUCKET_NAME) UnsentEdits(mDatabase).queue(bucket.name)
            return super.restore(bucket).also { restored ->
                restoredKeys[bucket.name] = restored.pending.keys + restored.queued.map { it.key }
            }
        }

        // Simperium's own does nothing.
        override fun reset(bucket: Bucket<*>) {
            mDatabase.delete(TABLE_NAME, "$FIELD_BUCKET = ?", arrayOf(bucket.name))
        }
    }
}
