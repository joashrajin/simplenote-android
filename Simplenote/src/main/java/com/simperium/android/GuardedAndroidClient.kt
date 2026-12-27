package com.simperium.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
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

    /** Where the buckets are stored. */
    val database: SQLiteDatabase get() = mDatabase

    /** The keys with changes that hadn't reached the server when the bucket [bucketName] was built. */
    fun restoredKeys(bucketName: String): Set<String> = restoredKeys[bucketName].orEmpty()

    override fun buildStorageProvider(): PersistentStore =
        super.buildStorageProvider().also { DatabaseMaintenance.stubIndexesIfEmpty(mDatabase) }

    // As in AndroidClient, apart from the guards.
    override fun buildChannelProvider(appId: String?) = WebSocketManager(
        mExecutor,
        appId,
        mSessionId,
        guardQueue(ResettableQueue()),
        guardSockets(AsyncWebSocketProvider(appId, mSessionId, mHttpClient)),
        mContext,
    )

    private inner class ResettableQueue : QueueSerializer(mDatabase) {
        override fun restore(bucket: Bucket<*>): Channel.SerializedQueue = super.restore(bucket).also { restored ->
            restoredKeys[bucket.name] = restored.pending.keys + restored.queued.map { it.key }
        }

        // Simperium's own does nothing.
        override fun reset(bucket: Bucket<*>) {
            mDatabase.delete(TABLE_NAME, "$FIELD_BUCKET = ?", arrayOf(bucket.name))
        }
    }
}
