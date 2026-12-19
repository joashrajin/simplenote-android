package com.automattic.simplenote

import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.ActionBar
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivity.IntentForResult
import org.robolectric.shadows.ShadowDialog

/**
 * Pins the NotesActivity entry points that the other NotesActivity tests leave open, before the
 * class moves to Kotlin: widget taps handled in onResume, the already-logged-in dialog, shared
 * text, the first-launch flags, trash/restore/undo, and the Simperium user callbacks.
 *
 * Where a test needs to see what reaches the notes repository, it swaps the activity's
 * NotesActivityStreams for one backed by a recording repository after launch.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityCallbacksCharacterizationTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val activityControllers = mutableListOf<ActivityController<NotesActivity>>()
    private val tracker = RecordingTracker()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        trackers().clear()
        AnalyticsTracker.isAnalyticsEnabled = { true }
        AnalyticsTracker.registerTracker(tracker)
    }

    @After
    fun tearDown() {
        AnalyticsTracker.isAnalyticsEnabled = { Simplenote.analyticsIsEnabled() }
        trackers().clear()
        ScreenshotDataOverrides.notesRepository = null
        NoteListAdapter.setDiffExecutorForTesting(null)
        activityControllers.asReversed().forEach { it.destroy() }
        activityControllers.clear()
    }

    @Test
    fun listWidgetTapIsTrackedOnEveryResumeWhileTheExtraStays() {
        val controller = launchController(
            widgetIntent(WidgetUtils.KEY_LIST_WIDGET_CLICK, Stat.NOTE_LIST_WIDGET_TAPPED)
        )

        assertEquals(listOf(LIST_WIDGET_TAPPED), widgetCalls())
        assertTrue(controller.get().intent.hasExtra(WidgetUtils.KEY_LIST_WIDGET_CLICK))

        controller.pause().resume()

        assertEquals(listOf(LIST_WIDGET_TAPPED, LIST_WIDGET_TAPPED), widgetCalls())
    }

    @Test
    fun listWidgetButtonCreatesOneNoteAndTheFlagSurvivesSavedState() {
        stubNewNote("widget-note")
        val controller = launchController()
        val activity = controller.get()
        tracker.calls.clear()

        activity.intent = Intent(activity.intent)
            .putExtra(WidgetUtils.KEY_LIST_WIDGET_CLICK, Stat.NOTE_LIST_WIDGET_BUTTON_TAPPED)
        controller.pause().resume()
        ScreenshotHarness.settle()

        assertEquals(listOf(LIST_WIDGET_BUTTON_TAPPED, NOTE_CREATED_FROM_LIST_WIDGET), widgetCalls())
        assertFalse(activity.intent.hasExtra(WidgetUtils.KEY_LIST_WIDGET_CLICK))
        val request = nextRequest(activity)
        assertEquals(NoteEditorActivity::class.java.name, request.intent.component?.className)
        assertEquals("widget-note", request.intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertTrue(request.intent.getBooleanExtra(NoteEditorFragment.ARG_NEW_NOTE, false))

        // The extra coming back does not create a second note in the same activity.
        activity.intent = Intent(activity.intent)
            .putExtra(WidgetUtils.KEY_LIST_WIDGET_CLICK, Stat.NOTE_LIST_WIDGET_BUTTON_TAPPED)
        controller.pause().resume()

        assertEquals(listOf(LIST_WIDGET_BUTTON_TAPPED, NOTE_CREATED_FROM_LIST_WIDGET), widgetCalls())
        assertNull(shadowOf(activity).nextStartedActivityForResult)

        // Nor in an activity restored from its saved state.
        val outState = Bundle()
        controller.pause().stop().saveInstanceState(outState)
        assertTrue(outState.getBoolean("STATE_NOTE_LIST_WIDGET_BUTTON_TAPPED"))
        tracker.calls.clear()

        val restored = Robolectric.buildActivity(NotesActivity::class.java, Intent(activity.intent))
        activityControllers += restored
        restored.setup(outState)
        ScreenshotHarness.settle()

        assertEquals(emptyList<String>(), widgetCalls())
        assertNull(shadowOf(restored.get()).nextStartedActivityForResult)
    }

    @Test
    fun signedOutWidgetTapsTrackTheSignInEventsAndOpenLogin() {
        setAccountRequired(true)
        val intent = Intent(appContext(), NotesActivity::class.java)
            .putExtra(WidgetUtils.KEY_WIDGET_CLICK, Stat.NOTE_WIDGET_SIGN_IN_TAPPED)
            .putExtra(WidgetUtils.KEY_LIST_WIDGET_CLICK, Stat.NOTE_LIST_WIDGET_SIGN_IN_TAPPED)

        val activity = launchController(intent).get()

        assertEquals(listOf(NOTE_WIDGET_SIGN_IN, LIST_WIDGET_SIGN_IN), widgetCalls())
        assertOpensLogin(activity)
    }

    @Test
    fun signedInWidgetSignInExtrasAreNotTracked() {
        val intent = Intent(appContext(), NotesActivity::class.java)
            .putExtra(WidgetUtils.KEY_WIDGET_CLICK, Stat.NOTE_WIDGET_SIGN_IN_TAPPED)
            .putExtra(WidgetUtils.KEY_LIST_WIDGET_CLICK, Stat.NOTE_LIST_WIDGET_SIGN_IN_TAPPED)

        val activity = launchController(intent).get()

        assertEquals(emptyList<String>(), widgetCalls())
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    fun alreadyLoggedInExtraShowsTheDialogOnceAndCancelKeepsTheActivity() {
        val intent = Intent(appContext(), NotesActivity::class.java)
            .putExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, true)

        val controller = launchController(intent)
        val activity = controller.get()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        val title = appContext().getString(R.string.dialog_already_logged_in_title)
        assertTrue(textsIn(dialog.window?.decorView).contains(title))
        assertEquals(
            appContext().getString(R.string.log_out),
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).text.toString()
        )
        assertEquals(
            appContext().getString(R.string.cancel),
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).text.toString()
        )
        assertFalse(activity.intent.hasExtra(NotesActivity.KEY_ALREADY_LOGGED_IN))

        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        ScreenshotHarness.settle()

        assertFalse(dialog.isShowing)
        assertFalse(activity.isFinishing)

        controller.pause().resume()

        assertSame(dialog, ShadowDialog.getLatestDialog())
    }

    @Test
    fun sharedTextAtLaunchCreatesANoteAndOpensItInTheEditor() {
        val intent = Intent(appContext(), NotesActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_SUBJECT, "Subject")
            .putExtra(Intent.EXTRA_TEXT, "Body")

        val activity = launchController(intent).get()

        assertTrue(tracker.calls.contains(NOTE_CREATED_FROM_SHARE))
        val request = nextRequest(activity)
        assertEquals(NoteEditorActivity::class.java.name, request.intent.component?.className)
        assertEquals("screenshot-note", request.intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertFalse(request.intent.hasExtra(NoteEditorFragment.ARG_NEW_NOTE))
        assertFalse(request.intent.hasExtra(NoteEditorFragment.ARG_MATCH_OFFSETS))
    }

    @Test
    fun sharedTextJoinsTheSubjectExceptForVoiceSharesAndSkipsEmptyText() {
        val controller = launchController()
        val repository = recordStreams(controller.get())
        tracker.calls.clear()

        controller.newIntent(shareIntent(Intent.ACTION_SEND, subject = "Subject", text = "Body"))
        controller.newIntent(shareIntent(VOICE_SHARE_ACTION, subject = "Note to self", text = "Dictated"))
        controller.newIntent(shareIntent(Intent.ACTION_SEND, subject = null, text = "Just text"))
        controller.newIntent(shareIntent(Intent.ACTION_SEND, subject = "Subject", text = ""))
        controller.newIntent(shareIntent(Intent.ACTION_SEND, subject = "Subject", text = null))
        idle()

        assertEquals(listOf("Subject\n\nBody", "Dictated", "Just text"), repository.created)
        assertEquals(3, tracker.calls.count { it == NOTE_CREATED_FROM_SHARE })
    }

    @Test
    fun firstLaunchMarksTheLaunchDoneRequiresAnAccountAndOpensLogin() {
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .remove(PrefUtils.PREF_FIRST_LAUNCH)
            .commit()

        val activity = launchController().get()

        assertFalse(PrefUtils.getBoolPref(appContext(), PrefUtils.PREF_FIRST_LAUNCH, true))
        assertTrue(PrefUtils.getBoolPref(appContext(), PrefUtils.PREF_ACCOUNT_REQUIRED, false))
        assertOpensLogin(activity)
    }

    @Test
    fun trashingANoteShowsTheUndoBarAndUndoRestoresIt() {
        val activity = launchController().get()
        val repository = recordStreams(activity)
        tracker.calls.clear()

        activity.trashNote("note-1", true)
        idle()

        assertEquals(listOf(listOf("note-1") to true), repository.trashed)
        assertEquals(appContext().getString(R.string.note_deleted), undoBarText(activity))
        assertEquals(listOf(NOTE_DELETED), tracker.calls.filter { it.startsWith("track:") })

        activity.onUndo()
        idle()

        assertEquals(listOf(listOf("note-1") to true, listOf("note-1") to false), repository.trashed)
    }

    @Test
    fun restoringANoteTracksTheRestoreWithoutAnUndoBar() {
        val activity = launchController().get()
        val repository = recordStreams(activity)
        tracker.calls.clear()

        activity.trashNote("note-1", false)
        idle()

        assertEquals(listOf(listOf("note-1") to false), repository.trashed)
        assertNull(undoBarText(activity))
        assertEquals(listOf(NOTE_RESTORED), tracker.calls.filter { it.startsWith("track:") })
    }

    @Test
    fun trashingANoteObjectTogglesItsDeletedState() {
        val activity = launchController().get()
        val repository = recordStreams(activity)
        val trashed = mock<Note> {
            on { simperiumKey } doReturn "note-9"
            on { isDeleted } doReturn true
        }

        activity.trashNote(trashed)
        idle()

        assertEquals(listOf(listOf("note-9") to false), repository.trashed)
    }

    @Test
    fun trashNoteIgnoresAMissingNoteOrKeyAndAFinishingActivity() {
        val activity = launchController().get()
        val repository = recordStreams(activity)
        tracker.calls.clear()

        activity.trashNote(null as Note?)
        activity.trashNote(null as String?, true)
        activity.finish()
        activity.trashNote("note-1", true)
        idle()

        assertEquals(emptyList<Pair<List<String>, Boolean>>(), repository.trashed)
        assertEquals(emptyList<String>(), tracker.calls.filter { it.startsWith("track:") })
    }

    @Test
    fun userStatusChangesDriveTheToolbarProgressAndLogin() {
        val activity = launchController().get()
        val actionBar = checkNotNull(activity.supportActionBar)
        assertFalse(isProgressShowing(actionBar))

        activity.onUserStatusChange(User.Status.AUTHORIZED)
        idle()

        assertTrue(isProgressShowing(actionBar))
        assertNull(shadowOf(activity).nextStartedActivityForResult)

        activity.onIndexingComplete()

        assertFalse(isProgressShowing(actionBar))

        activity.onUserStatusChange(User.Status.UNKNOWN)
        idle()

        assertFalse(isProgressShowing(actionBar))
        assertNull(shadowOf(activity).nextStartedActivityForResult)

        activity.onUserStatusChange(User.Status.NOT_AUTHORIZED)
        idle()

        assertOpensLogin(activity)
    }

    @Test
    fun userCreatedIsTrackedAsAccountCreated() {
        val activity = launchController().get()
        tracker.calls.clear()

        activity.onUserCreated(mock())

        assertEquals(listOf(ACCOUNT_CREATED), tracker.calls)
    }

    private fun launchController(
        intent: Intent = Intent(appContext(), NotesActivity::class.java)
    ): ActivityController<NotesActivity> {
        val controller = Robolectric.buildActivity(NotesActivity::class.java, intent).setup()
        activityControllers += controller
        ScreenshotHarness.settle()
        return controller
    }

    private fun widgetIntent(key: String, stat: Stat): Intent =
        Intent(appContext(), NotesActivity::class.java).putExtra(key, stat)

    private fun shareIntent(action: String, subject: String?, text: String?): Intent =
        Intent(appContext(), NotesActivity::class.java).setAction(action).apply {
            if (subject != null) putExtra(Intent.EXTRA_SUBJECT, subject)
            if (text != null) putExtra(Intent.EXTRA_TEXT, text)
        }

    private fun stubNewNote(key: String) {
        val note = mock<Note> {
            on { simperiumKey } doReturn key
        }
        val delegate = ScreenshotNotesRepository()
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by delegate {
            override suspend fun createNote(
                content: String,
                key: String?,
                isMarkdownEnabled: Boolean,
                tagString: String?,
            ): Note = note
        }
    }

    private fun recordStreams(activity: NotesActivity): RecordingNotesRepository {
        val repository = RecordingNotesRepository()
        NotesActivity::class.java.getDeclaredField("mNotesActivityStreams")
            .apply { isAccessible = true }
            .set(activity, NotesActivityStreams(repository, activity.lifecycleScope))
        return repository
    }

    private fun assertOpensLogin(activity: NotesActivity) {
        assertEquals(
            SimplenoteAuthenticationActivity::class.java.name,
            nextRequest(activity).intent.component?.className
        )
    }

    private fun nextRequest(activity: NotesActivity): IntentForResult =
        checkNotNull(shadowOf(activity).nextStartedActivityForResult) { "nothing was started for a result" }

    private fun widgetCalls(): List<String> =
        tracker.calls.filter { it.contains("WIDGET") || it.startsWith("track:LIST_NOTE_CREATED:") }

    private fun isProgressShowing(actionBar: ActionBar): Boolean =
        actionBar.displayOptions and ActionBar.DISPLAY_SHOW_CUSTOM != 0

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun setAccountRequired(required: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, required)
            .commit()
    }

    private fun undoBarText(activity: NotesActivity): String? = findTextViewWithId(
        activity.window.decorView,
        com.google.android.material.R.id.snackbar_text
    )?.text?.toString()

    private fun textsIn(root: View?): List<String> {
        val texts = mutableListOf<String>()
        fun walk(view: View?) {
            if (view is TextView) texts += view.text.toString()
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
        }
        walk(root)
        return texts
    }

    private fun findTextViewWithId(root: View?, id: Int): TextView? {
        if (root == null) return null
        if (root.id == id && root is TextView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findTextViewWithId(root.getChildAt(i), id)?.let { return it }
            }
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun trackers(): MutableList<*> {
        val field = AnalyticsTracker::class.java.getDeclaredField("TRACKERS").apply { isAccessible = true }
        return field.get(AnalyticsTracker) as MutableList<*>
    }

    private class RecordingNotesRepository(
        private val delegate: NotesRepository = ScreenshotNotesRepository()
    ) : NotesRepository by delegate {
        val created = mutableListOf<String>()
        val trashed = mutableListOf<Pair<List<String>, Boolean>>()

        override suspend fun createNote(
            content: String,
            key: String?,
            isMarkdownEnabled: Boolean,
            tagString: String?,
        ): Note {
            created += content
            return delegate.createNote(content, key, isMarkdownEnabled, tagString)
        }

        override suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note> {
            this.trashed += keys.toList() to trashed
            return emptyList()
        }
    }

    private class RecordingTracker : AnalyticsTracker.Tracker {
        val calls: MutableList<String> = mutableListOf()

        override fun track(stat: Stat, category: String?, label: String?) {
            calls.add("track:$stat:$category:$label")
        }

        override fun track(stat: Stat, category: String?, label: String?, properties: Map<String, *>?) {
            calls.add("track:$stat:$category:$label")
        }

        override fun refreshMetadata(username: String?) {
            calls.add("metadata:$username")
        }

        override fun flush() = Unit
    }

    private companion object {
        const val VOICE_SHARE_ACTION = "com.google.android.gm.action.AUTO_SEND"
        const val LIST_WIDGET_TAPPED = "track:NOTE_LIST_WIDGET_TAPPED:widget:note_list_widget_tapped"
        const val LIST_WIDGET_BUTTON_TAPPED =
            "track:NOTE_LIST_WIDGET_BUTTON_TAPPED:widget:note_list_widget_button_tapped"
        const val NOTE_CREATED_FROM_LIST_WIDGET = "track:LIST_NOTE_CREATED:note:note_list_widget"
        const val NOTE_WIDGET_SIGN_IN = "track:NOTE_WIDGET_SIGN_IN_TAPPED:widget:note_widget_sign_in_tapped"
        const val LIST_WIDGET_SIGN_IN = "track:NOTE_LIST_WIDGET_SIGN_IN_TAPPED:widget:note_list_widget_sign_in_tapped"
        const val NOTE_CREATED_FROM_SHARE = "track:LIST_NOTE_CREATED:note:external_share"
        const val NOTE_DELETED = "track:LIST_NOTE_DELETED:note:overflow_menu"
        const val NOTE_RESTORED = "track:EDITOR_NOTE_RESTORED:note:overflow_menu"
        const val ACCOUNT_CREATED = "track:USER_ACCOUNT_CREATED:user:account_created_from_login_activity"
    }
}
