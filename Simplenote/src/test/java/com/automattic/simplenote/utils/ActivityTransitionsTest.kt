package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ActivityTransitionsTest {

    @Test
    fun api34OverrideOpenRecordsAnOpenActivityTransition() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        ActivityTransitions.overrideOpen(activity, android.R.anim.fade_in, android.R.anim.fade_out)

        val shadow = shadowOf(activity)
        val open = shadow.getOverriddenActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN)
        assertNotNull("expected an OPEN activity transition on API 34+", open)
        val recorded = open!!
        assertEquals(android.R.anim.fade_in, recorded.enterAnim)
        assertEquals(android.R.anim.fade_out, recorded.exitAnim)
        val close = shadow.getOverriddenActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE)
        assertNull("expected no CLOSE activity transition", close)
    }

    @Test
    fun api34OverrideCloseRecordsACloseActivityTransition() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        ActivityTransitions.overrideClose(activity, 0, 0)

        val shadow = shadowOf(activity)
        val close = shadow.getOverriddenActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE)
        assertNotNull("expected a CLOSE activity transition on API 34+", close)
        val recorded = close!!
        assertEquals(0, recorded.enterAnim)
        assertEquals(0, recorded.exitAnim)
        val open = shadow.getOverriddenActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN)
        assertNull("expected no OPEN activity transition", open)
    }

    @Test
    @Config(sdk = [33])
    fun preApi34OverrideOpenFallsBackToOverridePendingTransition() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        ActivityTransitions.overrideOpen(activity, android.R.anim.fade_in, android.R.anim.fade_out)

        val shadow = shadowOf(activity)
        assertEquals(android.R.anim.fade_in, shadow.pendingTransitionEnterAnimationResourceId)
        assertEquals(android.R.anim.fade_out, shadow.pendingTransitionExitAnimationResourceId)
    }
}