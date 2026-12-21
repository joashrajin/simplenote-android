package com.automattic.simplenote

import android.app.Application
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Registered for every Robolectric test in robolectric.properties. Starting Sentry gives it a file observer, and
 * Robolectric's file observer thread never ends, even once stopped, so it would hold each test's application for
 * the rest of the run. Unit tests send no crash reports, so the crash logging library's Sentry start does nothing.
 */
@Implements(
    className = "com.automattic.android.tracks.crashlogging.internal.SentryErrorTrackerWrapper",
    isInAndroidSdk = false
)
class ShadowSentryErrorTrackerWrapper {
    @Implementation
    @Suppress("UNUSED_PARAMETER")
    fun initialize(context: Application, configure: (Any?) -> Unit) = Unit
}
