package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HapticFeedbackUtilsTest {

    private class RecordingView(context: Context) : View(context) {
        val performedConstants = mutableListOf<Int>()

        override fun performHapticFeedback(feedbackConstant: Int): Boolean {
            performedConstants.add(feedbackConstant)
            return true
        }
    }

    @Test
    fun api30AndAboveUsesConfirmClockTickAndReject() {
        val view = RecordingView(RuntimeEnvironment.getApplication())

        assertTrue(HapticFeedbackUtils.performConfirm(view))
        assertTrue(HapticFeedbackUtils.performClockTick(view))
        assertTrue(HapticFeedbackUtils.performReject(view))

        assertEquals(
            listOf(
                HapticFeedbackConstants.CONFIRM,
                HapticFeedbackConstants.CLOCK_TICK,
                HapticFeedbackConstants.REJECT,
            ),
            view.performedConstants,
        )
    }

    @Test
    @Config(sdk = [29])
    fun preApi30FallsBackForConfirmAndRejectWhileKeepingClockTick() {
        val view = RecordingView(RuntimeEnvironment.getApplication())

        assertTrue(HapticFeedbackUtils.performConfirm(view))
        assertTrue(HapticFeedbackUtils.performClockTick(view))
        assertTrue(HapticFeedbackUtils.performReject(view))

        assertEquals(
            listOf(
                HapticFeedbackConstants.VIRTUAL_KEY,
                HapticFeedbackConstants.CLOCK_TICK,
                HapticFeedbackConstants.LONG_PRESS,
            ),
            view.performedConstants,
        )
    }

    @Test
    @Config(sdk = [23])
    fun minSdkApi23UsesFallbackConstantsCleanly() {
        val view = RecordingView(RuntimeEnvironment.getApplication())

        assertTrue(HapticFeedbackUtils.performConfirm(view))
        assertTrue(HapticFeedbackUtils.performClockTick(view))
        assertTrue(HapticFeedbackUtils.performReject(view))

        assertEquals(
            listOf(
                HapticFeedbackConstants.VIRTUAL_KEY,
                HapticFeedbackConstants.CLOCK_TICK,
                HapticFeedbackConstants.LONG_PRESS,
            ),
            view.performedConstants,
        )
    }

    @Test
    fun disabledHapticFeedbackSkipsDispatch() {
        val view = RecordingView(RuntimeEnvironment.getApplication()).apply {
            isHapticFeedbackEnabled = false
        }

        assertFalse(HapticFeedbackUtils.performConfirm(view))
        assertFalse(HapticFeedbackUtils.performClockTick(view))
        assertFalse(HapticFeedbackUtils.performReject(view))
        assertTrue(view.performedConstants.isEmpty())
    }

    @Test
    fun nullViewReturnsFalseSafely() {
        assertFalse(HapticFeedbackUtils.performConfirm(null))
        assertFalse(HapticFeedbackUtils.performClockTick(null))
        assertFalse(HapticFeedbackUtils.performReject(null))
    }
}
