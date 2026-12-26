package com.automattic.simplenote.utils.crashlogging

import android.content.SharedPreferences
import com.automattic.android.tracks.crashlogging.CrashLogging
import com.automattic.android.tracks.crashlogging.JsException
import com.automattic.android.tracks.crashlogging.JsExceptionCallback
import com.automattic.simplenote.utils.PrefUtils

/**
 * Runs [crashLogging] only while the analytics choice allows it, and drops what is reported to it otherwise.
 *
 * The choice is followed through the value kept on the device. Every change reaches it, also one that another device
 * made and Simperium brought here, and it can be read before the buckets exist.
 */
class ConsentedCrashLogging(
    private val crashLogging: CrashLogging,
    private val preferences: SharedPreferences,
    private val close: () -> Unit,
    private val discardStored: () -> Unit,
    private val skipEarlierAnrs: () -> Unit,
) : CrashLogging {
    @Volatile
    private var isRunning = false

    // A field, because SharedPreferences holds its listeners weakly. A null key means all were cleared.
    private val choiceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == PrefUtils.PREF_ANALYTICS) followChoice()
    }

    override fun initialize() {
        preferences.registerOnSharedPreferenceChangeListener(choiceListener)
        if (PrefUtils.keptAnalyticsChoice(preferences)) start() else discardStored()
    }

    private fun followChoice() {
        val isAllowed = PrefUtils.keptAnalyticsChoice(preferences)
        if (isAllowed == isRunning) return

        if (isAllowed) {
            // Something that was being written while it closed must not be sent now
            discardStored()
            skipEarlierAnrs()
            start()
        } else {
            isRunning = false
            close()
            discardStored()
        }
    }

    private fun start() {
        crashLogging.initialize()
        isRunning = true
    }

    override fun recordEvent(message: String, category: String?) {
        if (isRunning) crashLogging.recordEvent(message, category)
    }

    override fun recordException(exception: Throwable, category: String?) {
        if (isRunning) crashLogging.recordException(exception, category)
    }

    override fun sendReport(exception: Throwable?, tags: Map<String, String>, message: String?) {
        if (isRunning) crashLogging.sendReport(exception, tags, message)
    }

    override fun sendJavaScriptReport(jsException: JsException, callback: JsExceptionCallback) {
        if (isRunning) {
            crashLogging.sendJavaScriptReport(jsException, callback)
        } else {
            callback.onReportSent(false)
        }
    }
}
