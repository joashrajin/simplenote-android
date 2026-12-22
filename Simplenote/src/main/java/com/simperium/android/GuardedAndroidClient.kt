package com.simperium.android

import android.content.Context
import com.simperium.android.WebSocketManager.ConnectionProvider
import com.simperium.client.Bucket
import com.simperium.client.Channel

/**
 * An [AndroidClient] whose queue of changes goes through [guardQueue], and its sockets through [guardSockets]. It is in
 * Simperium's package because the provider of the sockets is private to it.
 */
class GuardedAndroidClient(
    context: Context,
    private val guardQueue: (Channel.Serializer) -> Channel.Serializer,
    private val guardSockets: (ConnectionProvider) -> ConnectionProvider,
) : AndroidClient(context) {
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
        // Simperium's own does nothing.
        override fun reset(bucket: Bucket<*>) {
            mDatabase.delete(TABLE_NAME, "$FIELD_BUCKET = ?", arrayOf(bucket.name))
        }
    }
}
