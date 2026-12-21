package com.automattic.simplenote

import android.content.Context
import com.automattic.android.tracks.TracksClient
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Registered for every Robolectric test in robolectric.properties. A real [TracksClient] starts three threads that
 * never end and hold the context it was given, so each test's application would stay in memory for the rest of the
 * run. Without a client, AnalyticsTrackerNosara drops events, as it does when Tracks is not configured.
 */
@Implements(value = TracksClient::class, isInAndroidSdk = false)
class ShadowTracksClient {
    companion object {
        @JvmStatic
        @Implementation
        @Suppress("UNUSED_PARAMETER")
        fun getClient(context: Context?): TracksClient? = null
    }
}
