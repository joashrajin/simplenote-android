package com.automattic.simplenote.utils

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.VisibleForTesting

/**
 * Consistent haptic feedback across API levels: uses API 30+ semantic constants
 * ([HapticFeedbackConstants.CONFIRM], [HapticFeedbackConstants.REJECT]) alongside
 * [HapticFeedbackConstants.CLOCK_TICK] (API 21+), with tactile fallbacks on API 23-29.
 */
object HapticFeedbackUtils {

    @JvmStatic
    fun performConfirm(view: View?): Boolean = perform(view, confirmFeedbackConstant())

    @JvmStatic
    fun performClockTick(view: View?): Boolean = perform(view, clockTickFeedbackConstant())

    @JvmStatic
    fun performReject(view: View?): Boolean = perform(view, rejectFeedbackConstant())

    @VisibleForTesting
    internal fun confirmFeedbackConstant(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }

    @VisibleForTesting
    internal fun clockTickFeedbackConstant(): Int = HapticFeedbackConstants.CLOCK_TICK

    @VisibleForTesting
    internal fun rejectFeedbackConstant(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }

    private fun perform(view: View?, feedbackConstant: Int): Boolean {
        if (view == null || !view.isHapticFeedbackEnabled) {
            return false
        }
        return view.performHapticFeedback(feedbackConstant)
    }
}
