package com.automattic.simplenote

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.reset
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.Executor
import kotlin.concurrent.thread

/**
 * The server rejects the login token, e.g. after a password change on another device: Simperium reports NOT_AUTHORIZED
 * while the user still has a token. Logging out empties the store, so notes that have not synced get the warning that
 * Settings gives first, and nothing happens while another screen, such as the editor, is on top of the note list.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityRejectedLoginTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val controllers = mutableListOf<ActivityController<NotesActivity>>()
    private val events = mutableListOf<String>()
    private lateinit var authUtils: MockedStatic<AuthUtils>

    private var userStatus = User.Status.NOT_AUTHORIZED
    private var hasToken = true
    private var checkUnsyncedNotes: suspend () -> Boolean = { false }
    private var hasUnfinishedWrites: () -> Boolean = { false }
    private var notesForExport: List<Note> = emptyList()
    private var pane: NoteEditorFragment? = null

    private val user = mock<User> {
        on { status } doAnswer { userStatus }
        on { hasAccessToken() } doAnswer { hasToken }
        on { email } doReturn "user@example.com"
    }
    private val simperium = mock<Simperium> {
        on { user } doReturn user
        on { needsAuthorization() } doAnswer { !hasToken }
    }

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ScreenshotDataOverrides.simperium = simperium
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun hasUnsyncedNotes(): Boolean {
                events += "check"
                return checkUnsyncedNotes()
            }

            override fun hasUnfinishedWrites(): Boolean = this@NotesActivityRejectedLoginTest.hasUnfinishedWrites()

            override suspend fun allNotesForExport(): List<Note> = notesForExport
        }
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        setAccountRequired(false)
        authUtils = mockStatic(AuthUtils::class.java)
        authUtils.`when`<Any> { AuthUtils.logOut(any(), any()) }.thenAnswer { invocation ->
            events += "logout"
            // Logging out removes the token, so later status changes find no user at all.
            hasToken = false
            invocation.getArgument<Runnable>(1).run()
            null
        }
    }

    @After
    fun tearDown() {
        controllers.asReversed().forEach { runCatching { it.pause().stop().destroy() } }
        controllers.clear()
        authUtils.close()
        // The mocks' answers hold this test, which holds the mocks, and the inline mock maker keeps a mock's
        // stubbings and calls, among them the activity, for as long as the mock lives: without a reset, every
        // activity of this class stays in memory for the rest of the test run.
        reset(user, simperium)
        pane?.let { reset(it) }
        pane = null
        ScreenshotDataOverrides.simperium = null
        ScreenshotDataOverrides.notesRepository = null
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun aRejectedLoginWithoutUnsyncedNotesChecksThenOpensTheLoginScreen() {
        val activity = launch().get()

        assertEquals(listOf("check", "logout"), events)
        assertEquals(1, loginRequests(activity))
        assertEquals(0, showingDialogs().size)
    }

    @Test
    fun aRejectedLoginWithUnsyncedNotesWarnsWithTheSettingsWarning() {
        checkUnsyncedNotes = { true }
        val activity = launch().get()

        val dialog = warning()
        assertEquals(activity.getString(R.string.unsynced_notes), title(dialog))
        assertEquals(
            activity.getString(R.string.unsynced_notes_message),
            dialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
        )
        assertEquals(activity.getString(R.string.log_out_anyway), buttonText(dialog, DialogInterface.BUTTON_POSITIVE))
        assertEquals(
            activity.getString(R.string.export_unsynced_notes),
            buttonText(dialog, DialogInterface.BUTTON_NEUTRAL)
        )
        assertEquals(activity.getString(R.string.cancel), buttonText(dialog, DialogInterface.BUTTON_NEGATIVE))
        assertEquals(listOf("check"), events)
        assertEquals(0, loginRequests(activity))
        assertFalse(activity.isFinishing)
    }

    @Test
    fun logOutAnywayOpensTheLoginScreen() {
        checkUnsyncedNotes = { true }
        val activity = launch().get()

        click(warning(), DialogInterface.BUTTON_POSITIVE)

        assertEquals(listOf("check", "logout"), events)
        assertEquals(1, loginRequests(activity))
        assertEquals(0, showingDialogs().size)
    }

    @Test
    fun exportUnsyncedNotesWritesTheSettingsFileThenWarnsAgain() {
        checkUnsyncedNotes = { true }
        notesForExport = listOf(note("new", isNew = true), note("modified", modified = true), note("synced"))
        val file = tempFolder.newFile("unsynced.json")
        val controller = launch()
        val activity = controller.get()

        click(warning(), DialogInterface.BUTTON_NEUTRAL)
        val request = checkNotNull(shadowOf(activity).nextStartedActivityForResult).intent
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.action)
        assertEquals(setOf(Intent.CATEGORY_OPENABLE), request.categories)
        assertEquals("application/json", request.type)
        assertEquals(activity.getString(R.string.export_file), request.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals(0, showingDialogs().size)

        // The document picker covers the note list, which resumes once the picker hands the file back.
        controller.pause().stop()
        shadowOf(activity).receiveResult(request, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        controller.restart().resume()
        awaitToast()

        assertEquals(activity.getString(R.string.export_message_success), ShadowToast.getTextOfLatestToast())
        val activeNotes = JSONObject(file.readText()).getJSONArray("activeNotes")
        val ids = (0 until activeNotes.length()).map { activeNotes.getJSONObject(it).getString("id") }
        assertEquals(listOf("new", "modified"), ids)
        assertEquals(1, showingDialogs().size)
        assertFalse("logout" in events)
        assertEquals(0, loginRequests(activity))
    }

    @Test
    fun cancelDeletesNothingAndAsksAgainOnTheNextResume() {
        checkUnsyncedNotes = { true }
        val controller = launch()
        val activity = controller.get()

        click(warning(), DialogInterface.BUTTON_NEGATIVE)
        activity.onUserStatusChange(User.Status.NOT_AUTHORIZED)
        idle()

        assertEquals(0, showingDialogs().size)
        assertFalse("logout" in events)
        assertEquals(0, loginRequests(activity))
        assertFalse(activity.isFinishing)

        controller.pause().resume()
        idle()

        assertEquals(1, showingDialogs().size)
        assertFalse("logout" in events)
    }

    @Test
    fun fourStatusChangesShowOneWarning() {
        checkUnsyncedNotes = { true }
        userStatus = User.Status.AUTHORIZED
        val activity = launch().get()

        rejectLogin(activity, times = 4)

        assertEquals(1, showingDialogs().size)
        assertFalse("logout" in events)
        assertEquals(0, loginRequests(activity))
    }

    @Test
    fun fourStatusChangesOpenOneLoginScreen() {
        userStatus = User.Status.AUTHORIZED
        val activity = launch().get()

        rejectLogin(activity, times = 4)

        assertEquals(listOf("check", "logout"), events)
        assertEquals(1, loginRequests(activity))
    }

    @Test
    fun aResumeWhileTheStatusChangeIsCheckedShowsOneWarning() {
        val check = CompletableDeferred<Boolean>()
        checkUnsyncedNotes = { check.await() }
        userStatus = User.Status.AUTHORIZED
        val controller = launch()

        rejectLogin(controller.get(), times = 1)
        controller.pause().resume()
        idle()
        check.complete(true)
        idle()

        assertEquals(listOf("check"), events)
        assertEquals(1, showingDialogs().size)
    }

    @Test
    fun aWriteUnderWayWhenTheCheckAnswersIsCheckedForAgain() {
        var isWriting = true
        hasUnfinishedWrites = { isWriting.also { isWriting = false } }

        val activity = launch().get()

        assertEquals(listOf("check", "check", "logout"), events)
        assertEquals(1, loginRequests(activity))
    }

    @Test
    fun aWriteUnderWayThatLeavesAnUnsyncedNoteGetsTheWarning() {
        var checks = 0
        checkUnsyncedNotes = { ++checks > 1 }
        hasUnfinishedWrites = { checks == 1 }

        val activity = launch().get()

        assertEquals(listOf("check", "check"), events)
        assertEquals(1, showingDialogs().size)
        assertEquals(0, loginRequests(activity))
    }

    @Test
    fun rotatingWhileTheWarningIsOpenKeepsOneWarning() {
        checkUnsyncedNotes = { true }
        val controller = launch()
        assertEquals(1, showingDialogs().size)

        controller.recreate()
        idle()

        assertEquals(1, showingDialogs().size)
        assertFalse("logout" in events)
        assertEquals(0, loginRequests(controller.get()))
    }

    @Test
    fun aRejectedLoginUnderTheEditorWaitsUntilTheNoteListIsBack() {
        userStatus = User.Status.AUTHORIZED
        val controller = launch()
        val activity = controller.get()
        activity.onNoteSelected("note-1", null, false, false)
        val editor = checkNotNull(shadowOf(activity).nextStartedActivityForResult).intent
        assertEquals(NoteEditorActivity::class.java.name, editor.component?.className)
        controller.pause().stop()

        rejectLogin(activity, times = 1)

        assertEquals(emptyList<String>(), events)
        assertEquals(0, loginRequests(activity))

        shadowOf(activity).receiveResult(editor, Activity.RESULT_CANCELED, null)
        controller.restart().resume()
        idle()

        assertEquals(listOf("check", "logout"), events)
        assertEquals(1, loginRequests(activity))
    }

    // A large screen under 600dp wide, so single-pane until it is held sideways.
    @Test
    @Config(qualifiers = "w533dp-h853dp-large-port")
    fun theLargeScreenPaneIsSavedBeforeTheCheckAndClearedBeforeLogout() {
        userStatus = User.Status.AUTHORIZED
        val activity = launch().get()
        showEditorPane(activity)

        rejectLogin(activity, times = 1)

        // Saved again after the check, so that text typed during the check is not logged out.
        assertEquals(listOf("save pane", "check", "save pane", "clear pane", "logout"), events)
        assertEquals(1, loginRequests(activity))
    }

    @Test
    fun aWarningForALoginNoLongerRejectedClosesOnResume() {
        checkUnsyncedNotes = { true }
        val controller = launch()
        assertEquals(1, showingDialogs().size)

        // E.g. a login link for the same account logged in again meanwhile.
        userStatus = User.Status.AUTHORIZED
        controller.pause().resume()
        idle()

        assertEquals(0, showingDialogs().size)
        assertFalse("logout" in events)
    }

    @Test
    fun logOutAnywayDoesNothingOnceTheLoginIsNoLongerRejected() {
        checkUnsyncedNotes = { true }
        val activity = launch().get()
        val dialog = warning()

        userStatus = User.Status.AUTHORIZED
        click(dialog, DialogInterface.BUTTON_POSITIVE)

        assertFalse("logout" in events)
        assertEquals(0, loginRequests(activity))
    }

    // Settings takes over Simperium's one status listener and never gives it back.
    @Test
    fun aRejectedLoginAfterAVisitToSettingsStillReachesTheNoteList() {
        val listener = arrayOfNulls<User.StatusChangeListener>(1)
        doAnswer { invocation ->
            listener[0] = invocation.getArgument(0)
            null
        }.whenever(simperium).setUserStatusChangeListener(any())
        userStatus = User.Status.AUTHORIZED
        val controller = launch()
        simperium.setUserStatusChangeListener { }

        controller.pause().resume()
        idle()
        userStatus = User.Status.NOT_AUTHORIZED
        listener[0]!!.onUserStatusChange(User.Status.NOT_AUTHORIZED)
        idle()

        assertEquals(listOf("check", "logout"), events)
        assertEquals(1, loginRequests(controller.get()))
    }

    @Test
    fun anImportInProgressHoldsTheRejectedLogout() {
        val import = startImport()
        try {
            val activity = launch().get()

            assertEquals(listOf("check"), events)
            assertEquals(0, loginRequests(activity))
            assertEquals(activity.getString(R.string.import_in_progress_log_out), ShadowToast.getTextOfLatestToast())
        } finally {
            finishImport(import)
        }
    }

    @Test
    fun usingTheAppWithoutAnAccountStillWorks() {
        hasToken = false
        val activity = launch().get()

        assertEquals(emptyList<String>(), events)
        assertEquals(0, loginRequests(activity))
        assertEquals(0, showingDialogs().size)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun aFirstLaunchWithNoTokenOpensTheLoginScreenWithoutACheck() {
        hasToken = false
        setAccountRequired(true)
        val activity = launch().get()

        assertEquals(listOf("logout"), events)
        assertEquals(1, loginRequests(activity))
        assertEquals(0, showingDialogs().size)
    }

    private fun launch(): ActivityController<NotesActivity> {
        val controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        controllers += controller
        idle()
        return controller
    }

    // Simperium reports the status from its own threads, once for each bucket.
    private fun rejectLogin(activity: NotesActivity, times: Int) {
        userStatus = User.Status.NOT_AUTHORIZED
        thread { repeat(times) { activity.onUserStatusChange(User.Status.NOT_AUTHORIZED) } }.join()
        idle()
    }

    /**
     * Puts the activity in the state a large screen is in after rotating to landscape. The real editor pane cannot
     * attach here (NoteEditorFragment needs the production Simplenote application), so the orientation is switched in
     * place and a mock stands in for the pane.
     */
    private fun showEditorPane(activity: NotesActivity) {
        val editorPane = mock<NoteEditorFragment>()
        pane = editorPane
        // The pane saves nothing new: its save count stays the same.
        doAnswer {
            events += "save pane"
            0
        }.whenever(editorPane).saveNoteNow()
        doAnswer { events += "clear pane" }.whenever(editorPane).setPlaceholderVisible(true)
        NotesActivity::class.java.getDeclaredField("mNoteEditorFragment")
            .apply { isAccessible = true }
            .set(activity, editorPane)
        val landscape = Configuration(activity.resources.configuration)
        landscape.orientation = Configuration.ORIENTATION_LANDSCAPE
        @Suppress("DEPRECATION")
        activity.resources.updateConfiguration(landscape, activity.resources.displayMetrics)
        assertTrue(DisplayUtils.isTwoPane(activity))
    }

    // An import started from Settings that is still saving notes; complete the result to end it.
    private fun startImport(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        PreferencesStreams.importNotes(scope, null, { gate.await(); 1 }, { })
        assertTrue(PreferencesStreams.isImportRunning)
        return gate
    }

    private fun finishImport(gate: CompletableDeferred<Unit>) {
        gate.complete(Unit)
        repeat(500) {
            if (!PreferencesStreams.isImportRunning) return
            Thread.sleep(10)
        }
        assertFalse(PreferencesStreams.isImportRunning)
    }

    private fun loginRequests(activity: NotesActivity): Int {
        var count = 0
        while (true) {
            val request = shadowOf(activity).nextStartedActivityForResult ?: return count
            if (request.intent.component?.className == SimplenoteAuthenticationActivity::class.java.name) {
                count++
            }
        }
    }

    private fun showingDialogs(): List<Dialog> = ShadowDialog.getShownDialogs().filter { it.isShowing }

    private fun warning(): AlertDialog = showingDialogs().single() as AlertDialog

    private fun title(dialog: AlertDialog): String =
        dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)!!.text.toString()

    private fun buttonText(dialog: AlertDialog, which: Int): String = dialog.getButton(which).text.toString()

    private fun click(dialog: AlertDialog, which: Int) {
        dialog.getButton(which).performClick()
        idle()
    }

    private fun note(key: String, isNew: Boolean = false, modified: Boolean = false): Note = mock {
        on { simperiumKey } doReturn key
        on { content } doReturn key
        on { creationDateString } doReturn "created-$key"
        on { modificationDateString } doReturn "modified-$key"
        on { tags } doReturn ArrayList()
        on { publishedUrl } doReturn ""
        on { this.isNew } doReturn isNew
        on { isModified } doReturn modified
    }

    // The export write runs on Dispatchers.IO and posts its toast back to the main looper.
    private fun awaitToast() {
        repeat(200) {
            idle()
            if (ShadowToast.getLatestToast() != null) return
            Thread.sleep(10)
        }
    }

    private fun setAccountRequired(required: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, required)
            .commit()
    }

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
