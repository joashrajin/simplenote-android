package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Characterization of the search-match bar's deferred status refresh: the previous/next buttons
 * post the refresh through a handler bound to the main looper, so it runs on the main thread only
 * after the animation delay. Pinning the binding: a handler bound to any other looper would never
 * run the refresh when the main looper is idled.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteEditorActivitySearchHandlerTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun nextButtonDefersMatchStatusRefreshToMainLooper() {
        val activity = launchWithTwoMatches()
        val mainLooper = shadowOf(Looper.getMainLooper())
        val position = activity.findViewById<TextView>(R.id.text_position)
        val total = activity.findViewById<TextView>(R.id.text_total)
        val previous = activity.findViewById<View>(R.id.button_previous)
        val next = activity.findViewById<View>(R.id.button_next)

        assertEquals("1", position.text.toString())
        assertEquals("2", total.text.toString())
        assertFalse(previous.isEnabled)
        assertTrue(next.isEnabled)

        next.performClick()

        assertFalse("The refresh must be pending on the main looper", mainLooper.isIdle)
        mainLooper.idle()
        assertEquals(
            "The deferred refresh must not run before the animation delay elapses",
            "1",
            position.text.toString()
        )

        mainLooper.idleFor(1, TimeUnit.SECONDS)

        assertEquals("2", position.text.toString())
        assertTrue(previous.isEnabled)
        assertFalse(next.isEnabled)
    }

    @Test
    fun previousButtonDefersMatchStatusRefreshToMainLooper() {
        val activity = launchWithTwoMatches()
        val mainLooper = shadowOf(Looper.getMainLooper())
        val position = activity.findViewById<TextView>(R.id.text_position)
        val previous = activity.findViewById<View>(R.id.button_previous)
        val next = activity.findViewById<View>(R.id.button_next)

        next.performClick()
        mainLooper.idleFor(1, TimeUnit.SECONDS)
        assertEquals("2", position.text.toString())

        previous.performClick()

        mainLooper.idle()
        assertEquals(
            "The deferred refresh must not run before the animation delay elapses",
            "2",
            position.text.toString()
        )

        mainLooper.idleFor(1, TimeUnit.SECONDS)

        assertEquals("1", position.text.toString())
        assertFalse(previous.isEnabled)
        assertTrue(next.isEnabled)
    }

    private fun launchWithTwoMatches(): NoteEditorActivity {
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "0 0 3 7 0 0 7 3")
        return Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create().get()
    }
}