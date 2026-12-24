package com.automattic.simplenote

import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_NOTE
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.models.Note
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/**
 * Verifies that tapping Collaborate in the Share bottom sheet dismisses the sheet, launches
 * CollaboratorsActivity with the active note's Simperium key, tracks EDITOR_COLLABORATORS_ACCESSED,
 * shows no toast, and handles missing note or detached fragment state safely.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorFragmentShareCollaborateTest {
    private lateinit var controller: ActivityController<HiltTestActivity>
    private lateinit var activity: HiltTestActivity
    private lateinit var fragment: NoteEditorFragment
    private val tracker = RecordingTracker()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        resetTrackerState()
        AnalyticsTracker.isAnalyticsEnabled = { true }
        AnalyticsTracker.registerTracker(tracker)
        ShadowToast.reset()

        controller = Robolectric.buildActivity(HiltTestActivity::class.java).setup()
        activity = controller.get()
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(container)

        fragment = NoteEditorFragment()
        activity.supportFragmentManager.beginTransaction().add(container.id, fragment).commitNow()
        idle()
        tracker.calls.clear()
    }

    @After
    fun tearDown() {
        ReflectionHelpers.setField(fragment, "mNote", null)
        runCatching { controller.pause().stop().destroy() }
        AnalyticsTracker.isAnalyticsEnabled = { Simplenote.analyticsIsEnabled() }
        resetTrackerState()
        ShadowToast.reset()
    }

    @Test
    fun shareCollaborateDismissesSheetLaunchesCollaboratorsAndTracksAnalytics() {
        val note = Note("collab-note-key").apply { content = "Shared note" }
        val shareSheet = showShareSheetFor(note)

        shareSheet.dialog!!.findViewById<View>(R.id.share_collaborate_button).performClick()
        idle()

        assertFalse(shareSheet.isAdded)
        assertNull(activity.supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG))
        assertNull(ShadowToast.getLatestToast())

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(CollaboratorsActivity::class.java.name, startedIntent.component?.className)
        assertEquals("collab-note-key", startedIntent.getStringExtra(CollaboratorsActivity.NOTE_ID_ARG))
        assertEquals(
            listOf("track4:${Stat.EDITOR_COLLABORATORS_ACCESSED}:$CATEGORY_NOTE:collaborators_ui_accessed:null"),
            tracker.calls
        )
    }

    @Test
    fun shareCollaborateWithNullNoteDismissesSheetWithoutLaunchingOrTracking() {
        val note = Note("collab-note-key").apply { content = "Shared note" }
        val shareSheet = showShareSheetFor(note)
        ReflectionHelpers.setField(fragment, "mNote", null)

        shareSheet.dialog!!.findViewById<View>(R.id.share_collaborate_button).performClick()
        idle()

        assertFalse(shareSheet.isAdded)
        assertNull(activity.supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG))
        assertNull(shadowOf(activity).nextStartedActivity)
        assertNull(ShadowToast.getLatestToast())
        assertTrue("expected no analytics events, got ${tracker.calls}", tracker.calls.isEmpty())
    }

    @Test
    fun shareCollaborateWhenFragmentNotAttachedReturnsSafely() {
        val detachedFragment = NoteEditorFragment()
        ReflectionHelpers.setField(detachedFragment, "mNote", Note("collab-note-key"))

        detachedFragment.onShareCollaborateClicked()
        idle()

        assertNull(shadowOf(activity).nextStartedActivity)
        assertNull(ShadowToast.getLatestToast())
        assertTrue("expected no analytics events, got ${tracker.calls}", tracker.calls.isEmpty())
    }

    private fun showShareSheetFor(note: Note): ShareBottomSheetDialog {
        ReflectionHelpers.setField(fragment, "mNote", note)
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "showShareSheet")
        idle()
        val shareSheet =
            activity.supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG) as ShareBottomSheetDialog
        assertTrue(shareSheet.isAdded)
        assertTrue(shareSheet.dialog!!.isShowing)
        return shareSheet
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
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

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }

        private fun resetTrackerState() {
            val trackersField = AnalyticsTracker::class.java.getDeclaredField("TRACKERS")
            trackersField.isAccessible = true
            (trackersField.get(null) as MutableList<*>).clear()
            setOptionalField("pendingUsername", null)
            setOptionalField("hasPendingMetadata", false)
        }

        private fun setOptionalField(name: String, value: Any?) {
            try {
                val field = AnalyticsTracker::class.java.getDeclaredField(name)
                field.isAccessible = true
                field.set(null, value)
            } catch (_: NoSuchFieldException) {
            }
        }
    }
}
