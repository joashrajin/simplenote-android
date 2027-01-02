package com.automattic.simplenote

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CompletableDeferred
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.concurrent.Executor

/** Exporting unsynced notes from the warning that a login link's logout gives. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityLoginLinkExportTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val controllers = mutableListOf<ActivityController<NotesActivity>>()
    private lateinit var authUtils: MockedStatic<AuthUtils>
    private var logouts = 0
    private var userStatus = User.Status.AUTHORIZED
    private var hasUnsyncedNotes = true
    private var exportGate: CompletableDeferred<Unit>? = null

    private val user = mock<User> {
        on { status } doAnswer { userStatus }
        on { hasAccessToken() } doReturn true
        on { email } doReturn "user@example.com"
    }
    private val simperium = mock<Simperium> {
        on { user } doReturn user
        on { needsAuthorization() } doReturn false
    }

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        val notes = listOf(note("new", isNew = true), note("modified", modified = true), note("synced"))
        ScreenshotDataOverrides.simperium = simperium
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun hasUnsyncedNotes(): Boolean = this@NotesActivityLoginLinkExportTest.hasUnsyncedNotes

            override suspend fun allNotesForExport(): List<Note> {
                exportGate?.await()
                return notes
            }
        }
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext<Context>()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        authUtils = mockStatic(AuthUtils::class.java)
        authUtils.`when`<Any> { AuthUtils.logOut(any(), any()) }.thenAnswer { invocation ->
            logouts++
            invocation.getArgument<Runnable>(1).run()
            null
        }
    }

    @After
    fun tearDown() {
        exportGate?.complete(Unit)
        waitFor { !PreferencesStreams.isExportRunning }
        controllers.asReversed().forEach { runCatching { it.pause().stop().destroy() } }
        controllers.clear()
        authUtils.close()
        // The mocks' answers hold this test and its activities, see NotesActivityRejectedLoginTest.
        reset(user, simperium)
        ScreenshotDataOverrides.simperium = null
        ScreenshotDataOverrides.notesRepository = null
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun exportingWritesTheUnsyncedNotesThenWarnsAgain() {
        val activity = launchAndWarn().get()
        val file = tempFolder.newFile("unsynced.json")

        val request = tapExport(activity)
        deliver(activity, request, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        awaitToast()

        assertEquals(activity.getString(R.string.export_message_success), ShadowToast.getTextOfLatestToast())
        assertEquals(listOf("new", "modified"), exportedIds(file))
        assertWarning(activity)
        assertEquals(0, logouts)
    }

    @Test
    fun cancellingTheFilePickerWarnsAgain() {
        val activity = launchAndWarn().get()

        deliver(activity, tapExport(activity), Activity.RESULT_CANCELED, null)

        assertWarning(activity)
        assertEquals(0, logouts)
    }

    @Test
    fun aPickerResultWithoutAFileWarnsAgain() {
        val activity = launchAndWarn().get()

        deliver(activity, tapExport(activity), Activity.RESULT_OK, Intent())

        assertEquals(activity.getString(R.string.export_message_failure), ShadowToast.getTextOfLatestToast())
        assertWarning(activity)
        assertEquals(0, logouts)
    }

    @Test
    fun aFileThatCannotBeWrittenWarnsAgain() {
        val activity = launchAndWarn().get()
        val folder = tempFolder.newFolder("not-a-file")

        deliver(activity, tapExport(activity), Activity.RESULT_OK, Intent().setData(Uri.fromFile(folder)))
        awaitToast()

        assertEquals(activity.getString(R.string.export_message_failure), ShadowToast.getTextOfLatestToast())
        assertWarning(activity)
        assertEquals(0, logouts)
    }

    @Test
    fun recreatingWhileThePickerIsOpenStillExportsAndWarnsOnce() {
        val controller = launchAndWarn()
        val request = tapExport(controller.get())
        val file = tempFolder.newFile("recreated.json")

        controller.recreate()
        deliver(controller.get(), request, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        awaitToast()

        assertEquals(listOf("new", "modified"), exportedIds(file))
        assertWarning(controller.get())
        assertEquals(0, logouts)
    }

    @Test
    fun aListKilledBehindThePickerStillExportsAndWarnsOnce() {
        val first = launchAndWarn()
        val request = tapExport(first.get())
        val file = tempFolder.newFile("killed.json")
        val state = Bundle()
        first.pause().stop().saveInstanceState(state).destroy()
        controllers.remove(first)

        // The system starts the new instance from the link's intent again, and hands it the result before it resumes.
        val controller = Robolectric.buildActivity(NotesActivity::class.java, linkIntent())
        controllers += controller
        controller.create(state).start().restoreInstanceState(state)
        deliver(controller.get(), request, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        controller.resume().visible()
        awaitToast()

        assertEquals(listOf("new", "modified"), exportedIds(file))
        assertWarning(controller.get())
        assertEquals(0, logouts)
    }

    @Test
    fun aPickerCancelledAfterTheListWasKilledShowsOnlyTheWarning() {
        val first = launchAndWarn()
        val request = tapExport(first.get())
        val state = Bundle()
        first.pause().stop().saveInstanceState(state).destroy()
        controllers.remove(first)

        val controller = Robolectric.buildActivity(NotesActivity::class.java, linkIntent())
        controllers += controller
        controller.create(state).start().restoreInstanceState(state)
        deliver(controller.get(), request, Activity.RESULT_CANCELED, null)
        controller.resume().visible()
        idle()

        assertWarning(controller.get())
    }

    @Test
    fun aSecondLoginLinkCannotLogOutWhileTheExportIsReading() {
        val gate = CompletableDeferred<Unit>().also { exportGate = it }
        val first = launchAndWarn().get()
        val file = tempFolder.newFile("slow.json")
        deliver(first, tapExport(first), Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        assertTrue(PreferencesStreams.isExportRunning)

        // Another tap on a link starts a new note list, which knows nothing about the export.
        val second = launchAndWarn().get()
        click(showingDialogs().last() as AlertDialog, DialogInterface.BUTTON_POSITIVE)

        assertEquals(0, logouts)
        assertFalse(second.isFinishing)
        assertEquals(second.getString(R.string.export_in_progress_log_out), ShadowToast.getTextOfLatestToast())

        gate.complete(Unit)
        waitFor { !PreferencesStreams.isExportRunning }
        assertEquals(listOf("new", "modified"), exportedIds(file))
    }

    @Test
    fun aSecondLoginLinkWithNothingUnsyncedCannotLogOutWhileTheExportIsReading() {
        exportGate = CompletableDeferred()
        val first = launchAndWarn().get()
        val file = tempFolder.newFile("slow.json")
        deliver(first, tapExport(first), Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))

        hasUnsyncedNotes = false
        val second = launch().get()
        click(showingDialogs().last() as AlertDialog, DialogInterface.BUTTON_POSITIVE)

        assertEquals(0, logouts)
        assertFalse(second.isFinishing)
    }

    @Test
    fun aRejectedLoginCannotLogOutWhileTheExportIsReading() {
        exportGate = CompletableDeferred()
        val first = launchAndWarn().get()
        val file = tempFolder.newFile("slow.json")
        deliver(first, tapExport(first), Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))

        hasUnsyncedNotes = false
        userStatus = User.Status.NOT_AUTHORIZED
        val controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        controllers += controller
        idle()

        assertEquals(0, logouts)
        assertEquals(
            controller.get().getString(R.string.export_in_progress_log_out),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    private fun linkIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), NotesActivity::class.java)
            .putExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, true)

    private fun launch(): ActivityController<NotesActivity> {
        val controller = Robolectric.buildActivity(NotesActivity::class.java, linkIntent()).setup()
        controllers += controller
        idle()
        return controller
    }

    private fun launchAndWarn(): ActivityController<NotesActivity> {
        val controller = launch()
        click(showingDialogs().last() as AlertDialog, DialogInterface.BUTTON_POSITIVE)
        return controller
    }

    private fun tapExport(activity: NotesActivity): Int {
        click(showingDialogs().last() as AlertDialog, DialogInterface.BUTTON_NEUTRAL)
        val request = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.intent.action)
        return request.requestCode
    }

    private fun deliver(activity: NotesActivity, requestCode: Int, resultCode: Int, data: Intent?) {
        activity.activityResultRegistry.dispatchResult(requestCode, resultCode, data)
        idle()
    }

    private fun assertWarning(activity: NotesActivity) {
        val dialog = showingDialogs().single() as AlertDialog
        assertEquals(
            activity.getString(R.string.unsynced_notes_message),
            dialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
        )
        assertEquals(
            activity.getString(R.string.export_unsynced_notes),
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).text.toString(),
        )
    }

    private fun showingDialogs(): List<Dialog> = ShadowDialog.getShownDialogs().filter { it.isShowing }

    private fun click(dialog: AlertDialog, which: Int) {
        dialog.getButton(which).performClick()
        idle()
    }

    private fun exportedIds(file: File): List<String> {
        val activeNotes = JSONObject(file.readText()).getJSONArray("activeNotes")
        return (0 until activeNotes.length()).map { activeNotes.getJSONObject(it).getString("id") }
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
    private fun awaitToast() = waitFor { ShadowToast.getLatestToast() != null }

    private fun waitFor(condition: () -> Boolean) {
        repeat(500) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue(condition())
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
