package com.automattic.simplenote.utils.crashlogging

import android.util.Log
import com.automattic.simplenote.Simplenote
import io.sentry.Sentry
import java.io.File
import java.io.IOException

// CrashLogging can start Sentry but not stop it

private const val SENTRY_CACHE_DIR = "sentry"

// Closing waits this long at most twice on the main thread: for Sentry's tasks, and for a report being sent
private const val CLOSE_WAIT_MILLIS = 50L

// Records which "not responding" report was the last one, so that it is not sent again
private const val LAST_ANR_MARKER = "last_anr_report"

fun closeSentry() {
    // Closing would otherwise send what is queued, and wait for that on the main thread. Some wait is needed:
    // Sentry unregisters its network callback in a task, and would have two after the next start
    Sentry.getCurrentScopes().options.apply {
        shutdownTimeoutMillis = CLOSE_WAIT_MILLIS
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

/**
 * Marks "not responding" reports up to [now] as sent. Android keeps its own record of them, which Sentry reads when
 * it starts, so without this it would send one from while sharing was off.
 */
fun skipEarlierAnrs(cacheDir: File, now: Long = System.currentTimeMillis()) {
    File(cacheDir, SENTRY_CACHE_DIR).listFiles { file -> file.isDirectory }?.forEach { folder ->
        try {
            File(folder, LAST_ANR_MARKER).writeText(now.toString())
        } catch (exception: IOException) {
            Log.w(Simplenote.TAG, "Unable to mark earlier reports as sent", exception)
        }
    }
}
