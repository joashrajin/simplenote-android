package com.automattic.simplenote.utils

import android.app.Application
import android.os.Bundle
import android.os.Looper
import com.automattic.simplenote.utils.ResendCooldownController.Companion.RESEND_COOLDOWN_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ResendCooldownControllerTest {
    private val ticks = mutableListOf<Int>()
    private var finished = 0

    @Test
    fun aWaitThatStartsReportsItsWholeLength() {
        val cooldown = newController()
        assertFalse(cooldown.isActive())
        assertNull(cooldown.secondsLeft())

        cooldown.start()

        assertTrue(cooldown.isActive())
        assertEquals(60, cooldown.secondsLeft())
        assertEquals(60, ticks.first())
        assertEquals(0, finished)
    }

    @Test
    fun secondsAreRoundedUpAndNeverZero() {
        assertEquals(60, ResendCooldownController.toSeconds(59_001L))
        assertEquals(59, ResendCooldownController.toSeconds(59_000L))
        assertEquals(2, ResendCooldownController.toSeconds(1_001L))
        assertEquals(1, ResendCooldownController.toSeconds(1L))
        assertEquals(1, ResendCooldownController.toSeconds(0L))
    }

    @Test
    fun theSecondsCountDownAndTheEndIsReportedOnce() {
        val cooldown = newController()
        cooldown.start(3_000L)

        idle(1_000L)
        assertEquals(2, ticks.last())
        idle(2_000L)

        assertEquals(1, finished)
        assertFalse(cooldown.isActive())
        assertNull(cooldown.secondsLeft())
        idle(5_000L)
        assertEquals(1, finished)
    }

    @Test
    fun startingAgainReplacesTheRunningWait() {
        val cooldown = newController()
        cooldown.start(3_000L)
        idle(2_000L)

        cooldown.start(3_000L)
        idle(2_000L)

        assertEquals(0, finished)
        idle(1_000L)
        assertEquals(1, finished)
    }

    @Test
    fun aSavedWaitGoesOnWithWhatIsLeft() {
        val first = newController()
        first.start()
        idle(20_000L)
        val saved = Bundle()
        first.saveState(saved)
        first.cancel()
        ticks.clear()

        val second = newController()
        second.restoreState(saved)
        assertTrue(ticks.isEmpty())
        second.resumeIfActive()

        assertEquals(listOf(40), ticks.take(1))
        idle(40_000L)
        assertEquals(1, finished)
    }

    @Test
    fun withNothingSavedNoWaitStarts() {
        val cooldown = newController()

        cooldown.restoreState(null)
        cooldown.resumeIfActive()
        idle(RESEND_COOLDOWN_MS)

        assertFalse(cooldown.isActive())
        assertTrue(ticks.isEmpty())
        assertEquals(0, finished)
    }

    @Test
    fun aCancelledWaitCallsNothingMoreAndKeepsItsDeadline() {
        val cooldown = newController()
        cooldown.start(5_000L)
        idle(1_000L)

        cooldown.cancel()
        val reported = ticks.size
        assertTrue(cooldown.isActive())
        idle(5_000L)

        assertEquals(reported, ticks.size)
        assertEquals(0, finished)
        assertFalse(cooldown.isActive())
    }

    private fun newController() = ResendCooldownController(
        onSecondsLeft = { ticks += it },
        onFinished = { finished++ },
    )

    private fun idle(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
}
