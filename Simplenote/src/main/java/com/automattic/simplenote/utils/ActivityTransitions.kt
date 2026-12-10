package com.automattic.simplenote.utils

import android.app.Activity
import android.os.Build

/**
 * Applies activity transitions consistently across API levels, using
 * [Activity.overrideActivityTransition] on API 34+ and the deprecated
 * [Activity.overridePendingTransition] below it.
 */
object ActivityTransitions {

    @JvmStatic
    fun overrideOpen(activity: Activity, enterAnim: Int, exitAnim: Int) {
        apply(activity, Activity.OVERRIDE_TRANSITION_OPEN, enterAnim, exitAnim)
    }

    @JvmStatic
    fun overrideClose(activity: Activity, enterAnim: Int, exitAnim: Int) {
        apply(activity, Activity.OVERRIDE_TRANSITION_CLOSE, enterAnim, exitAnim)
    }

    @Suppress("DEPRECATION")
    private fun apply(activity: Activity, transition: Int, enterAnim: Int, exitAnim: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overrideActivityTransition(transition, enterAnim, exitAnim)
        } else {
            activity.overridePendingTransition(enterAnim, exitAnim)
        }
    }
}