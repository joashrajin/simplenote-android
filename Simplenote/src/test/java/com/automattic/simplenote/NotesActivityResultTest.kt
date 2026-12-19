package com.automattic.simplenote

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.core.app.ActivityOptionsCompat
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
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.google.android.material.navigation.NavigationView
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivity.IntentForResult

/**
 * Pins what NotesActivity launches for a result and what it does when each result comes back:
 * preferences, the note editor (opened from the activity and from the note list's new-note path)
 * and the login screen. Every test starts the real launch and hands the result back through the
 * activity, so the tests do not depend on how the activity receives results.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityResultTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val activityControllers = mutableListOf<ActivityController<NotesActivity>>()
    private val tracker = RecordingTracker()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        // Skip the first-launch welcome flow: it would set PREF_ACCOUNT_REQUIRED and onResume
        // would bounce to the login activity.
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
        NoteListAdapter.setDiffExecutorForTesting(null)
        activityControllers.asReversed().forEach { it.destroy() }
        activityControllers.clear()
        ScreenshotDataOverrides.notesRepository = null
    }

    @Test
    fun settingsOpensPreferencesForAResult() {
        val activity = launchActivity()

        val request = openPreferences(activity)

        assertEquals(PreferencesActivity::class.java.name, request.intent.component?.className)
        assertNull(request.intent.extras)
        assertNull(request.options)
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    fun preferencesResultRefreshesTheNoteListWhateverTheResultCode() {
        val activity = launchActivity()
        val viewModel = viewModelOf(activity)
        val sequenceBefore = refreshSequenceOf(viewModel)

        // PreferencesActivity never sets a result, so a cancel without data is what really arrives.
        shadowOf(activity).receiveResult(openPreferences(activity).intent, Activity.RESULT_CANCELED, null)

        assertEquals(sequenceBefore + 1, refreshSequenceOf(viewModel))
        ScreenshotHarness.settle()
        assertNotNull(viewModel.noteList.value)
        assertEquals(View.VISIBLE, emptyView(activity).visibility)
        assertEquals(appContext().getString(R.string.empty_notes_all), emptyText(activity))

        shadowOf(activity).receiveResult(openPreferences(activity).intent, Activity.RESULT_OK, Intent())

        assertEquals(sequenceBefore + 2, refreshSequenceOf(viewModel))
    }

    @Test
    fun selectingANoteOpensTheEditorForAResult() {
        val activity = launchActivity()

        activity.onNoteSelected("note-1", "1 2 3", true, false)
        val request = nextRequest(activity)

        assertEquals(NoteEditorActivity::class.java.name, request.intent.component?.className)
        assertEquals("note-1", request.intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertTrue(request.intent.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false))
        assertFalse(request.intent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true))
        assertEquals("1 2 3", request.intent.getStringExtra(NoteEditorFragment.ARG_MATCH_OFFSETS))
        assertFalse(request.intent.hasExtra(NoteEditorFragment.ARG_NEW_NOTE))
        assertNull(request.options)

        activity.onNoteSelected("note-2", null, false, true)
        val withoutOffsets = nextRequest(activity)

        assertEquals("note-2", withoutOffsets.intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertFalse(withoutOffsets.intent.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true))
        assertTrue(withoutOffsets.intent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false))
        assertFalse(withoutOffsets.intent.hasExtra(NoteEditorFragment.ARG_MATCH_OFFSETS))
    }

    @Test
    fun editorResultWithDeletedNoteShowsUndoBar() {
        val activity = launchActivity()
        val data = Intent().putExtra(Simplenote.DELETED_NOTE_ID, "note-1")

        shadowOf(activity).receiveResult(openEditor(activity).intent, Activity.RESULT_OK, data)
        idle()

        assertEquals(appContext().getString(R.string.note_deleted), undoBarText(activity))
    }

    @Test
    fun editorResultCanceledOrWithoutDeletedNoteShowsNoUndoBar() {
        val activity = launchActivity()
        val data = Intent().putExtra(Simplenote.DELETED_NOTE_ID, "note-1")

        shadowOf(activity).receiveResult(openEditor(activity).intent, Activity.RESULT_CANCELED, data)
        shadowOf(activity).receiveResult(openEditor(activity).intent, Activity.RESULT_OK, Intent())
        shadowOf(activity).receiveResult(openEditor(activity).intent, Activity.RESULT_OK, null)
        shadowOf(activity).receiveResult(openEditor(activity).intent, Activity.RESULT_CANCELED, null)
        idle()

        assertNull(undoBarText(activity))
    }

    @Test
    fun editorResultWithSelectedNoteIsIgnoredOutsideLargeLandscape() {
        val activity = launchActivity()

        shadowOf(activity).receiveResult(openEditor(activity).intent, Activity.RESULT_OK, selectedNoteResult())
        idle()

        assertNull(shadowOf(activity).nextStartedActivityForResult)
        assertNull(activity.supportFragmentManager.findFragmentByTag(ShortcutDialogFragment.DIALOG_TAG))
        assertNull(undoBarText(activity))
    }

    // The editor hands the note back when a large screen is rotated to landscape while it is open.
    @Test
    @Config(qualifiers = "xlarge-port")
    fun editorResultWithSelectedNoteInLargeLandscapeSelectsItInThePaneAndReopensShortcuts() {
        val activity = launchActivity()
        val request = openEditor(activity)
        val editor = rotateToLandscapeWithEditorPane(activity)

        shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, selectedNoteResult())
        ScreenshotHarness.settle()

        verify(editor).setNote("note-2", null)
        assertEquals("note-2", pendingSelectedNoteIdOf(activity))
        assertNotNull(activity.supportFragmentManager.findFragmentByTag(ShortcutDialogFragment.DIALOG_TAG))
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    @Config(qualifiers = "xlarge-port")
    fun editorResultWithSelectedNoteInLargeLandscapeLeavesShortcutsClosedUnlessTheyWereOpen() {
        val activity = launchActivity()
        val request = openEditor(activity)
        val editor = rotateToLandscapeWithEditorPane(activity)
        val data = Intent().putExtra(Simplenote.SELECTED_NOTE_ID, "note-2")

        shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, data)
        ScreenshotHarness.settle()

        verify(editor).setNote("note-2", null)
        assertNull(activity.supportFragmentManager.findFragmentByTag(ShortcutDialogFragment.DIALOG_TAG))
    }

    @Test
    @Config(qualifiers = "xlarge-port")
    fun editorResultWithDeletedNoteWinsOverSelectedNoteInLargeLandscape() {
        val activity = launchActivity()
        val request = openEditor(activity)
        val editor = rotateToLandscapeWithEditorPane(activity)
        val data = selectedNoteResult().putExtra(Simplenote.DELETED_NOTE_ID, "note-1")

        shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, data)
        idle()

        assertEquals(appContext().getString(R.string.note_deleted), undoBarText(activity))
        verify(editor, never()).setNote(any(), anyOrNull())
        assertNull(activity.supportFragmentManager.findFragmentByTag(ShortcutDialogFragment.DIALOG_TAG))
    }

    // Rotating a large screen back to portrait reopens the current note in the editor, without a transition.
    @Test
    @Config(qualifiers = "xlarge-port")
    fun rotatingALargeScreenToPortraitReopensTheCurrentNoteForAResultWithoutATransition() {
        val activity = launchActivity()
        val note = mock<Note> {
            on { simperiumKey } doReturn "note-1"
            on { isMarkdownEnabled } doReturn true
            on { isPreviewEnabled } doReturn false
        }
        activity.setCurrentNote(note)

        activity.onConfigurationChanged(Configuration(activity.resources.configuration))
        val request = nextRequest(activity)

        assertEquals(NoteEditorActivity::class.java.name, request.intent.component?.className)
        assertEquals("note-1", request.intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertTrue(request.intent.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false))
        assertFalse(request.intent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true))
        assertFalse(request.intent.hasExtra(NoteEditorFragment.ARG_MATCH_OFFSETS))
        val expectedOptions = contentsOf(ActivityOptionsCompat.makeCustomAnimation(activity, 0, 0).toBundle())
        assertFalse(expectedOptions.isNullOrEmpty())
        assertEquals(expectedOptions, contentsOf(request.options))

        val data = Intent().putExtra(Simplenote.DELETED_NOTE_ID, "note-1")
        shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, data)
        idle()

        assertEquals(appContext().getString(R.string.note_deleted), undoBarText(activity))
    }

    @Test
    fun newNoteFromTheListOpensTheEditorForAResultThatTheActivityHandles() {
        val note = mock<Note> {
            on { simperiumKey } doReturn "new-note"
            on { isMarkdownEnabled } doReturn true
            on { isPreviewEnabled } doReturn false
        }
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun createNote(
                content: String,
                key: String?,
                isMarkdownEnabled: Boolean,
                tagString: String?,
            ): Note = note
        }
        val activity = launchActivity()
        val fragment = activity.getNoteListFragment()

        fragment.addNote("Groceries")
        ScreenshotHarness.settle()
        val request = nextRequest(activity)

        assertEquals(NoteEditorActivity::class.java.name, request.intent.component?.className)
        assertEquals("new-note", request.intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertTrue(request.intent.getBooleanExtra(NoteEditorFragment.ARG_NEW_NOTE, false))
        assertTrue(request.intent.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false))
        assertFalse(request.intent.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true))
        assertFalse(request.intent.hasExtra(NoteEditorFragment.ARG_MATCH_OFFSETS))
        assertNull(request.options)

        val data = Intent().putExtra(Simplenote.DELETED_NOTE_ID, "new-note")
        shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, data)
        idle()

        assertEquals(appContext().getString(R.string.note_deleted), undoBarText(activity))
    }

    // The activity can be destroyed and recreated while the editor is on top of it.
    @Test
    fun editorResultIsStillHandledAfterTheActivityIsRecreated() {
        val controller = launchController()
        val requestCode = openEditor(controller.get()).requestCode

        controller.recreate()
        ScreenshotHarness.settle()
        val recreated = controller.get()
        val data = Intent().putExtra(Simplenote.DELETED_NOTE_ID, "note-1")
        shadowOf(recreated).callOnActivityResult(requestCode, Activity.RESULT_OK, data)
        idle()

        assertEquals(appContext().getString(R.string.note_deleted), undoBarText(recreated))
    }

    @Test
    fun startLoginActivityOpensAuthenticationForAResult() {
        val activity = launchActivity()

        val request = openLogin(activity)

        assertEquals(SimplenoteAuthenticationActivity::class.java.name, request.intent.component?.className)
        assertNull(request.intent.extras)
        assertNull(request.options)
    }

    @Test
    fun resumingWithInvalidAuthenticationOpensLoginAndACancelFinishes() {
        setAccountRequired(true)
        val activity = launchActivity()
        val request = nextRequest(activity)
        assertEquals(SimplenoteAuthenticationActivity::class.java.name, request.intent.component?.className)

        shadowOf(activity).receiveResult(request.intent, Activity.RESULT_CANCELED, null)

        assertTrue(activity.isFinishing)
    }

    @Test
    fun loginCancelFinishesWhenAccountRequired() {
        val activity = launchActivity()
        setAccountRequired(true)

        shadowOf(activity).receiveResult(openLogin(activity).intent, Activity.RESULT_CANCELED, null)
        ScreenshotHarness.settle()

        assertTrue(activity.isFinishing)
    }

    @Test
    fun loginCancelDoesNotFinishWhenAccountNotRequired() {
        val activity = launchActivity()

        shadowOf(activity).receiveResult(openLogin(activity).intent, Activity.RESULT_CANCELED, null)
        ScreenshotHarness.settle()

        assertFalse(activity.isFinishing)
    }

    @Test
    fun loginSuccessDoesNotFinishEvenWhenAuthenticationIsStillInvalid() {
        val activity = launchActivity()
        setAccountRequired(true)

        shadowOf(activity).receiveResult(openLogin(activity).intent, Activity.RESULT_OK, null)
        ScreenshotHarness.settle()

        assertFalse(activity.isFinishing)
    }

    @Test
    fun everyLoginResultIsTrackedAsSignedIn() {
        val activity = launchActivity()
        val canceled = openLogin(activity)
        val succeeded = openLogin(activity)
        tracker.calls.clear()

        shadowOf(activity).receiveResult(canceled.intent, Activity.RESULT_CANCELED, null)

        assertEquals(listOf("metadata:null", SIGNED_IN), tracker.calls)

        shadowOf(activity).receiveResult(succeeded.intent, Activity.RESULT_OK, Intent())

        assertEquals(listOf("metadata:null", SIGNED_IN, "metadata:null", SIGNED_IN), tracker.calls)
    }

    // Simperium can report NOT_AUTHORIZED after the activity is gone. The login launcher is
    // unregistered by then, so launching it would throw IllegalStateException.
    @Test
    fun notAuthorizedAfterTheActivityIsDestroyedOpensNothingAndDoesNotThrow() {
        val controller = launchController()
        val activity = controller.get()
        controller.pause().stop().destroy()
        activityControllers -= controller

        activity.onUserStatusChange(User.Status.NOT_AUTHORIZED)
        idle()

        assertTrue(activity.isDestroyed)
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    fun aResultForOneLaunchDoesNotRunAnotherLaunchsHandling() {
        val activity = launchActivity()
        setAccountRequired(true)
        val viewModel = viewModelOf(activity)
        val sequenceBefore = refreshSequenceOf(viewModel)
        val preferences = openPreferences(activity)
        val editor = openEditor(activity)
        val login = openLogin(activity)
        tracker.calls.clear()
        val deleted = Intent().putExtra(Simplenote.DELETED_NOTE_ID, "note-1")

        shadowOf(activity).receiveResult(preferences.intent, Activity.RESULT_CANCELED, deleted)
        idle()

        assertEquals(sequenceBefore + 1, refreshSequenceOf(viewModel))
        assertNull(undoBarText(activity))
        assertEquals(emptyList<String>(), tracker.calls)
        assertFalse(activity.isFinishing)

        shadowOf(activity).receiveResult(editor.intent, Activity.RESULT_CANCELED, null)
        idle()

        assertEquals(sequenceBefore + 1, refreshSequenceOf(viewModel))
        assertEquals(emptyList<String>(), tracker.calls)
        assertFalse(activity.isFinishing)

        shadowOf(activity).receiveResult(login.intent, Activity.RESULT_OK, deleted)
        idle()

        assertEquals(sequenceBefore + 1, refreshSequenceOf(viewModel))
        assertNull(undoBarText(activity))
        assertEquals(listOf("metadata:null", SIGNED_IN), tracker.calls)
    }

    private fun launchController(): ActivityController<NotesActivity> {
        val controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        activityControllers += controller
        ScreenshotHarness.settle()
        return controller
    }

    private fun launchActivity(): NotesActivity = launchController().get()

    private fun nextRequest(activity: NotesActivity): IntentForResult =
        checkNotNull(shadowOf(activity).nextStartedActivityForResult) { "nothing was started for a result" }

    private fun openPreferences(activity: NotesActivity): IntentForResult {
        val navigationView = activity.findViewById<NavigationView>(R.id.navigation_view)
        // NavigationView routes selection through its own package-private listener field. Driving
        // that listener plus the drawer toggle directly keeps the test independent of the drawer
        // close animation, which Robolectric does not run to completion.
        val listener = navigationView.field<NavigationView.OnNavigationItemSelectedListener>(
            NavigationView::class.java, "listener"
        )
        assertFalse(listener.onNavigationItemSelected(navigationView.menu.findItem(TagsAdapter.SETTINGS_ID)))
        activity.field<ActionBarDrawerToggle>(NotesActivity::class.java, "mDrawerToggle")
            .onDrawerClosed(navigationView)
        return nextRequest(activity)
    }

    private fun openEditor(activity: NotesActivity): IntentForResult {
        activity.onNoteSelected("note-1", null, false, false)
        return nextRequest(activity)
    }

    private fun openLogin(activity: NotesActivity): IntentForResult {
        activity.startLoginActivity()
        return nextRequest(activity)
    }

    /**
     * Puts the activity in the state a large screen is in after rotating to landscape. The real
     * editor pane cannot attach here (NoteEditorFragment needs the production Simplenote
     * application), so the orientation is switched in place and a mock stands in for the pane.
     */
    private fun rotateToLandscapeWithEditorPane(activity: NotesActivity): NoteEditorFragment {
        val editor = mock<NoteEditorFragment>()
        NotesActivity::class.java.getDeclaredField("mNoteEditorFragment")
            .apply { isAccessible = true }
            .set(activity, editor)
        val landscape = Configuration(activity.resources.configuration)
        landscape.orientation = Configuration.ORIENTATION_LANDSCAPE
        @Suppress("DEPRECATION")
        activity.resources.updateConfiguration(landscape, activity.resources.displayMetrics)
        assertTrue(DisplayUtils.isLargeScreenLandscape(activity))
        return editor
    }

    private fun selectedNoteResult(): Intent = Intent()
        .putExtra(Simplenote.SELECTED_NOTE_ID, "note-2")
        .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
        .putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false)
        .putExtra(ShortcutDialogFragment.DIALOG_VISIBLE, true)

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun setAccountRequired(required: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, required)
            .commit()
    }

    private fun emptyView(activity: NotesActivity): View =
        activity.getNoteListFragment().requireView().findViewById(android.R.id.empty)

    private fun emptyText(activity: NotesActivity): String =
        emptyView(activity).findViewById<TextView>(R.id.text).text.toString()

    private fun undoBarText(activity: NotesActivity): String? = findTextViewWithId(
        activity.window.decorView,
        com.google.android.material.R.id.snackbar_text
    )?.text?.toString()

    private fun contentsOf(bundle: Bundle?): Map<String, Any?>? =
        bundle?.keySet()?.associateWith { key -> @Suppress("DEPRECATION") bundle.get(key) }

    @Suppress("UNCHECKED_CAST")
    private fun <T> Any.field(owner: Class<*>, name: String): T {
        val field = owner.getDeclaredField(name).apply { isAccessible = true }
        return field.get(this) as T
    }

    private fun viewModelOf(activity: NotesActivity): NoteListViewModel =
        activity.getNoteListFragment()
            .field<NoteListViewModel>(NoteListFragment::class.java, "mViewModel")

    private fun refreshSequenceOf(viewModel: NoteListViewModel): Long =
        viewModel.field<Long>(NoteListViewModel::class.java, "refreshSequence")

    private fun pendingSelectedNoteIdOf(activity: NotesActivity): String? =
        activity.getNoteListFragment().field<String?>(NoteListFragment::class.java, "pendingSelectedNoteId")

    private fun trackers(): MutableList<*> =
        AnalyticsTracker.field<MutableList<*>>(AnalyticsTracker::class.java, "TRACKERS")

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
        const val SIGNED_IN = "track:USER_SIGNED_IN:user:signed_in_from_login_activity"
    }
}
