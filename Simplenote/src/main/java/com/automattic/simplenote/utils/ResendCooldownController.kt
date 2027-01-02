package com.automattic.simplenote.utils

import android.os.Bundle
import android.os.CountDownTimer
import android.os.SystemClock
import android.widget.Button
import androidx.annotation.StringRes
import kotlin.math.ceil

class ResendCooldownController(
    @StringRes private val defaultLabelRes: Int,
    @StringRes private val cooldownLabelRes: Int,
    private val buttonProvider: () -> Button?,
    private val onFinished: (Button?) -> Unit = { button ->
        button?.isEnabled = true
        button?.setText(defaultLabelRes)
    },
) {
    private var timer: CountDownTimer? = null
    private var cooldownEndElapsedRealtime: Long = 0L

    fun isActive(): Boolean = cooldownEndElapsedRealtime > SystemClock.elapsedRealtime()

    fun remainingMillis(): Long = (cooldownEndElapsedRealtime - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    fun start(durationMs: Long = RESEND_COOLDOWN_MS) {
        cancel()
        if (durationMs <= 0L) {
            cooldownEndElapsedRealtime = 0L
            onFinished(buttonProvider())
            return
        }
        cooldownEndElapsedRealtime = SystemClock.elapsedRealtime() + durationMs
        buttonProvider()?.isEnabled = false
        updateButtonLabel(durationMs)
        timer = object : CountDownTimer(durationMs, COUNTDOWN_INTERVAL_MS) {
            override fun onTick(millisUntilFinished: Long) {
                updateButtonLabel(millisUntilFinished)
            }

            override fun onFinish() {
                cooldownEndElapsedRealtime = 0L
                timer = null
                onFinished(buttonProvider())
            }
        }.start()
    }

    fun resumeIfActive() {
        val remainingMs = remainingMillis()
        if (remainingMs > 0L) {
            start(remainingMs)
        }
    }

    fun saveState(outState: Bundle) {
        outState.putLong(STATE_COOLDOWN_END_ELAPSED, cooldownEndElapsedRealtime)
    }

    fun restoreState(savedInstanceState: Bundle?) {
        cooldownEndElapsedRealtime = savedInstanceState?.getLong(STATE_COOLDOWN_END_ELAPSED, 0L) ?: 0L
    }

    fun updateButtonLabel(millisRemaining: Long) {
        val button = buttonProvider() ?: return
        val secondsRemaining = secondsRemaining(millisRemaining)
        button.text = button.context.getString(cooldownLabelRes, secondsRemaining)
    }

    fun cancel() {
        timer?.cancel()
        timer = null
    }

    companion object {
        const val RESEND_COOLDOWN_MS = 60_000L
        const val COUNTDOWN_INTERVAL_MS = 1_000L
        const val STATE_COOLDOWN_END_ELAPSED = "state_cooldown_end_elapsed"

        internal fun secondsRemaining(millisRemaining: Long): Int =
            ceil(millisRemaining / 1_000.0).toInt().coerceAtLeast(1)
    }
}
