package com.automattic.simplenote.utils

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.widget.Button
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ResendCooldownControllerTest {
    private lateinit var context: Application
    private lateinit var button: Button

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        button = Button(context).apply {
            setText(R.string.confirmation_resend_email)
        }
    }

    @Test
    fun startDisablesButtonSetsCountdownLabelAndMarksActive() {
        val controller = newController()

        assertFalse(controller.isActive())
        assertEquals(0L, controller.remainingMillis())

        controller.start()

        assertTrue(controller.isActive())
        assertTrue(
            controller.remainingMillis() in
                (ResendCooldownController.RESEND_COOLDOWN_MS - 1_000L)..ResendCooldownController.RESEND_COOLDOWN_MS,
        )
        assertFalse(button.isEnabled)
        assertEquals(
            context.getString(R.string.confirmation_resend_email_cooldown, 60),
            button.text.toString(),
        )
    }

    @Test
    fun tickRoundingUsesCeilingAndClampsToAtLeastOneSecond() {
        assertEquals(60, ResendCooldownController.secondsRemaining(60_000L))
        assertEquals(60, ResendCooldownController.secondsRemaining(59_001L))
        assertEquals(59, ResendCooldownController.secondsRemaining(59_000L))
        assertEquals(2, ResendCooldownController.secondsRemaining(1_001L))
        assertEquals(1, ResendCooldownController.secondsRemaining(1_000L))
        assertEquals(1, ResendCooldownController.secondsRemaining(1L))
        assertEquals(1, ResendCooldownController.secondsRemaining(0L))

        val controller = newController()
        controller.start(5_000L)
        assertEquals(
            context.getString(R.string.confirmation_resend_email_cooldown, 5),
            button.text.toString(),
        )

        shadowOf(Looper.getMainLooper()).idleFor(1_500L, TimeUnit.MILLISECONDS)

        assertEquals(
            context.getString(R.string.confirmation_resend_email_cooldown, 4),
            button.text.toString(),
        )
    }

    @Test
    fun expiryReenablesButtonRestoresDefaultLabelAndClearsActiveState() {
        val controller = newController()
        controller.start()

        shadowOf(Looper.getMainLooper()).idleFor(ResendCooldownController.RESEND_COOLDOWN_MS, TimeUnit.MILLISECONDS)

        assertFalse(controller.isActive())
        assertEquals(0L, controller.remainingMillis())
        assertTrue(button.isEnabled)
        assertEquals(
            context.getString(R.string.confirmation_resend_email),
            button.text.toString(),
        )
    }

    @Test
    fun customFinishCallbackCanKeepButtonDisabledOnExpiry() {
        var canReenable = false
        val controller = ResendCooldownController(
            defaultLabelRes = R.string.confirmation_resend_email,
            cooldownLabelRes = R.string.confirmation_resend_email_cooldown,
            buttonProvider = { button },
            onFinished = { target ->
                if (canReenable) {
                    target?.isEnabled = true
                    target?.setText(R.string.confirmation_resend_email)
                }
            },
        )
        controller.start(2_000L)

        shadowOf(Looper.getMainLooper()).idleFor(2_000L, TimeUnit.MILLISECONDS)

        assertFalse(controller.isActive())
        assertFalse(button.isEnabled)

        canReenable = true
        controller.start(2_000L)
        shadowOf(Looper.getMainLooper()).idleFor(2_000L, TimeUnit.MILLISECONDS)

        assertTrue(button.isEnabled)
        assertEquals(
            context.getString(R.string.confirmation_resend_email),
            button.text.toString(),
        )
    }

    @Test
    fun saveAndRestoreStateResumesFromRemainingDurationAcrossRotation() {
        val original = newController()
        original.start()

        shadowOf(Looper.getMainLooper()).idleFor(20_000L, TimeUnit.MILLISECONDS)

        val savedState = Bundle()
        original.cancel()
        original.saveState(savedState)

        val restoredButton = Button(context).apply {
            setText(R.string.confirmation_resend_email)
        }
        val restored = ResendCooldownController(
            defaultLabelRes = R.string.confirmation_resend_email,
            cooldownLabelRes = R.string.confirmation_resend_email_cooldown,
            buttonProvider = { restoredButton },
        )
        restored.restoreState(savedState)
        restored.resumeIfActive()

        assertTrue(restored.isActive())
        assertTrue(restored.remainingMillis() in 39_001L..40_000L)
        assertFalse(restoredButton.isEnabled)
        assertEquals(
            context.getString(R.string.confirmation_resend_email_cooldown, 40),
            restoredButton.text.toString(),
        )

        shadowOf(Looper.getMainLooper()).idleFor(40_000L, TimeUnit.MILLISECONDS)

        assertFalse(restored.isActive())
        assertTrue(restoredButton.isEnabled)
        assertEquals(
            context.getString(R.string.confirmation_resend_email),
            restoredButton.text.toString(),
        )
    }

    @Test
    fun restoreWithoutSavedDeadlineDoesNotStartCooldown() {
        val controller = newController()

        controller.restoreState(null)
        controller.resumeIfActive()

        assertFalse(controller.isActive())
        assertTrue(button.isEnabled)
        assertEquals(
            context.getString(R.string.confirmation_resend_email),
            button.text.toString(),
        )
    }

    @Test
    fun cancelStopsTimerCallbacksWhilePreservingSavedDeadline() {
        var finishCount = 0
        val controller = ResendCooldownController(
            defaultLabelRes = R.string.confirmation_resend_email,
            cooldownLabelRes = R.string.confirmation_resend_email_cooldown,
            buttonProvider = { button },
            onFinished = {
                finishCount++
            },
        )
        controller.start(5_000L)

        shadowOf(Looper.getMainLooper()).idleFor(1_000L, TimeUnit.MILLISECONDS)
        controller.cancel()

        val savedState = Bundle()
        controller.saveState(savedState)
        assertTrue(savedState.getLong(ResendCooldownController.STATE_COOLDOWN_END_ELAPSED) > 0L)

        val labelAtCancel = button.text.toString()
        shadowOf(Looper.getMainLooper()).idleFor(5_000L, TimeUnit.MILLISECONDS)

        assertEquals(0, finishCount)
        assertEquals(labelAtCancel, button.text.toString())
    }

    private fun newController(): ResendCooldownController = ResendCooldownController(
        defaultLabelRes = R.string.confirmation_resend_email,
        cooldownLabelRes = R.string.confirmation_resend_email_cooldown,
        buttonProvider = { button },
    )
}
