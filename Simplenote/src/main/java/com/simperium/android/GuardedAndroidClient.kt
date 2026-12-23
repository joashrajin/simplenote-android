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

    /** The keys with changes that hadn't reached the server when the bucket [bucketName] was built. */
    fun restoredKeys(bucketName: String): Set<String> = restoredKeys[bucketName].orEmpty()

    /**
     * Counts distinct entity keys per non-null value in [PersistentStore.INDEXES_TABLE] for [bucketName]
     * and [indexName], keeping only exact matches in [targetValues].
     */
    fun countDistinctKeysByIndexValue(
        bucketName: String,
        indexName: String,
        targetValues: Set<String>,
    ): Map<String, Int> = countDistinctKeysByIndexValue(mDatabase, bucketName, indexName, targetValues)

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

    companion object {
        private const val COUNT_DISTINCT_KEYS_BY_INDEX_VALUE_SQL =
            "SELECT value, COUNT(DISTINCT key) " +
                "FROM ${PersistentStore.INDEXES_TABLE} " +
                "WHERE bucket = ? AND name = ? AND value IS NOT NULL " +
                "GROUP BY value"

        fun countDistinctKeysByIndexValue(
            database: SQLiteDatabase,
            bucketName: String,
            indexName: String,
            targetValues: Set<String>,
        ): Map<String, Int> {
            if (targetValues.isEmpty()) {
                return emptyMap()
            }
            val counts = HashMap<String, Int>(targetValues.size)
            database.rawQuery(
                COUNT_DISTINCT_KEYS_BY_INDEX_VALUE_SQL,
                arrayOf(bucketName, indexName),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val value = cursor.getString(0)
                    if (!value.isNullOrEmpty() && value in targetValues) {
                        counts[value] = cursor.getInt(1)
                    }
                }
            }
            return counts
        }
    }
}
