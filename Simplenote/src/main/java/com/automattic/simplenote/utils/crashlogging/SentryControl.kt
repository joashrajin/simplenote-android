package com.automattic.simplenote.utils.crashlogging

import io.sentry.Sentry
import java.io.File

// CrashLogging can start Sentry but not stop it

private const val SENTRY_CACHE_DIR = "sentry"

// Records which "not responding" report was the last one, so that it is not sent again
private const val LAST_ANR_MARKER = "last_anr_report"

fun closeSentry() {
    // Closing would otherwise send what is queued, and wait for that on the main thread
    Sentry.getCurrentScopes().options.apply {
        shutdownTimeoutMillis = 0
        flushTimeoutMillis = 0
    }
    Sentry.close()
}

/** Deletes what Sentry has stored to send, which it would do when it next starts. */
fun discardStoredReports(cacheDir: File) {
    File(cacheDir, SENTRY_CACHE_DIR).walkBottomUp()
        .filter { it.isFile && it.name != LAST_ANR_MARKER }
        .forEach { it.delete() }
}
