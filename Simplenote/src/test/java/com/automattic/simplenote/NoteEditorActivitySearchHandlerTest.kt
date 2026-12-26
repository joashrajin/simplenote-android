package com.automattic.simplenote

import android.content.Intent
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Characterization of the unified search-match bar's navigation updates: clicking next/previous
 * updates the match counter immediately and wraps around across match bounds.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteEditorActivitySearchHandlerTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun nextButtonUpdatesMatchStatusAndWrapsAround() {
        val activity = launchWithTwoMatches()
        val matchCount = activity.findViewById<TextView>(R.id.find_match_count)
        val previous = activity.findViewById<View>(R.id.button_previous)
        val next = activity.findViewById<View>(R.id.button_next)

        assertEquals("1 of 2", matchCount.text.toString())
        assertTrue(previous.isEnabled)
        assertTrue(next.isEnabled)

        next.performClick()
        assertEquals("2 of 2", matchCount.text.toString())
        assertTrue(previous.isEnabled)
        assertTrue(next.isEnabled)

        next.performClick()
        assertEquals("1 of 2", matchCount.text.toString())
    }

    @Test
    fun previousButtonUpdatesMatchStatusAndWrapsAround() {
        val activity = launchWithTwoMatches()
        val matchCount = activity.findViewById<TextView>(R.id.find_match_count)
        val previous = activity.findViewById<View>(R.id.button_previous)
        val next = activity.findViewById<View>(R.id.button_next)

        previous.performClick()
        assertEquals("2 of 2", matchCount.text.toString())
        assertTrue(previous.isEnabled)
        assertTrue(next.isEnabled)

        next.performClick()
        assertEquals("1 of 2", matchCount.text.toString())
    }

    private fun launchWithTwoMatches(): NoteEditorActivity {
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "0 0 3 7 0 0 7 3")
        return Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create().get()
    }
}
