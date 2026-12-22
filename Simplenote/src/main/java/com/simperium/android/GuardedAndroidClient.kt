package com.simperium.android

import android.content.Context
import com.simperium.android.WebSocketManager.ConnectionProvider

/**
 * An [AndroidClient] whose sockets go through [guard]. It is in Simperium's package because the provider of the sockets
 * is private to it.
 */
class GuardedAndroidClient(
    context: Context,
    private val guard: (ConnectionProvider) -> ConnectionProvider,
) : AndroidClient(context) {
    // As in AndroidClient, apart from the guard.
    override fun buildChannelProvider(appId: String?) = WebSocketManager(
        mExecutor,
        appId,
        mSessionId,
        QueueSerializer(mDatabase),
        guard(AsyncWebSocketProvider(appId, mSessionId, mHttpClient)),
        mContext,
    )
}
