package com.automattic.simplenote

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.utils.WidgetUtils
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The note editor reads the widget-click stat out of its launch extras and forwards it to the
 * widget analytics funnel. The read must keep matching the enum the widget wrote, or a widget tap
 * is silently dropped from the funnel.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteEditorActivityWidgetClickTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val tracker = RecordingTracker()
    private var simplenoteMock: MockedStatic<Simplenote>? = null

    @Before
    fun setUp() {
        resetTrackerState()
        simplenoteMock = mockStatic(Simplenote::class.java).also { mock ->
            mock.`when`<Boolean> { Simplenote.analyticsIsEnabled() }.thenReturn(true)
        }
        AnalyticsTracker.registerTracker(tracker)
    }

    @After
    fun tearDown() {
        try {
            simplenoteMock?.close()
        } finally {
            resetTrackerState()
        }
    }

    @Test
    fun noteWidgetClickExtraTracksNoteTapped() {
        launchWithExtra(WidgetUtils.KEY_WIDGET_CLICK, Stat.NOTE_WIDGET_NOTE_TAPPED)

        assertTrue(
            "expected NOTE_WIDGET_NOTE_TAPPED to be tracked, got ${tracker.calls}",
            tracker.calls.contains("track4:NOTE_WIDGET_NOTE_TAPPED:widget:note_widget_note_tapped:null")
        )
    }

    @Test
    fun noteListWidgetClickExtraTracksNoteTapped() {
        launchWithExtra(WidgetUtils.KEY_LIST_WIDGET_CLICK, Stat.NOTE_LIST_WIDGET_NOTE_TAPPED)

        assertTrue(
            "expected NOTE_LIST_WIDGET_NOTE_TAPPED to be tracked, got ${tracker.calls}",
            tracker.calls.contains("track4:NOTE_LIST_WIDGET_NOTE_TAPPED:widget:note_list_widget_note_tapped:null")
        )
    }

    private fun launchWithExtra(key: String, stat: Stat) {
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
            .putExtra(key, stat)
        Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create()
    }

    private class RecordingTracker : AnalyticsTracker.Tracker {
        val calls: MutableList<String> = mutableListOf()

        override fun track(stat: Stat, category: String?, label: String?) {
            calls.add("track3:$stat:$category:$label")
        }

        override fun track(stat: Stat, category: String?, label: String?, properties: Map<String, *>?) {
            calls.add("track4:$stat:$category:$label:$properties")
        }

        override fun refreshMetadata(username: String?) {
            calls.add("metadata:$username")
        }

        override fun flush() {
            calls.add("flush")
        }
    }

    private companion object {
        fun resetTrackerState() {
            val trackersField = AnalyticsTracker::class.java.getDeclaredField("TRACKERS")
            trackersField.isAccessible = true
            (trackersField.get(null) as MutableList<*>).clear()
            setOptionalField("pendingUsername", null)
            setOptionalField("hasPendingMetadata", false)
        }

        fun setOptionalField(name: String, value: Any?) {
            try {
                val field = AnalyticsTracker::class.java.getDeclaredField(name)
                field.isAccessible = true
                field.set(null, value)
            } catch (_: NoSuchFieldException) {
            }
        }
    }
}