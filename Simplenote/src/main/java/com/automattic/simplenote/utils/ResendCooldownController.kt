package com.automattic.simplenote.utils

import android.os.Bundle
import android.os.CountDownTimer
import android.os.SystemClock
import kotlin.math.ceil

/**
 * The wait before another email can be asked for. [onSecondsLeft] is called as the wait starts and then every second,
 * and [onFinished] when it is over. The end is an elapsed-realtime deadline, so that a rebuilt screen goes on with
 * what is left: [restoreState], then [resumeIfActive] once the views are there.
 */
class ResendCooldownController(
    private val onSecondsLeft: (Int) -> Unit,
    private val onFinished: () -> Unit,
) {
    private var timer: CountDownTimer? = null
    private var endElapsedRealtime = 0L

    private fun millisLeft(): Long = endElapsedRealtime - SystemClock.elapsedRealtime()

    fun isActive(): Boolean = millisLeft() > 0L

    /** Null when no wait is running. */
    fun secondsLeft(): Int? = millisLeft().takeIf { it > 0L }?.let(::toSeconds)

    fun start(durationMs: Long = RESEND_COOLDOWN_MS) {
        cancel()
        endElapsedRealtime = SystemClock.elapsedRealtime() + durationMs
        onSecondsLeft(toSeconds(durationMs))
        timer = object : CountDownTimer(durationMs, COUNTDOWN_INTERVAL_MS) {
            override fun onTick(millisUntilFinished: Long) {
                onSecondsLeft(toSeconds(millisUntilFinished))
            }

            override fun onFinish() {
                endElapsedRealtime = 0L
                timer = null
                onFinished()
            }
        }.start()
    }

    fun resumeIfActive() {
        val millisLeft = millisLeft()
        if (millisLeft > 0L) {
            start(millisLeft)
        }
    }

    fun saveState(outState: Bundle) {
        outState.putLong(STATE_COOLDOWN_END_ELAPSED, endElapsedRealtime)
    }

    fun restoreState(savedInstanceState: Bundle?) {
        endElapsedRealtime = savedInstanceState?.getLong(STATE_COOLDOWN_END_ELAPSED, 0L) ?: 0L
    }

    /** Stops the calls. The deadline is kept. */
    fun cancel() {
        timer?.cancel()
        timer = null
    }

    companion object {
        const val RESEND_COOLDOWN_MS = 60_000L
        private const val COUNTDOWN_INTERVAL_MS = 1_000L
        private const val STATE_COOLDOWN_END_ELAPSED = "state_cooldown_end_elapsed"

        internal fun toSeconds(millis: Long): Int = ceil(millis / 1_000.0).toInt().coerceAtLeast(1)
    }
}
