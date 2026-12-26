package com.automattic.simplenote

import android.content.DialogInterface
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.simperium.client.Channel
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.User
import com.simperium.util.JSONDiff
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask

/**
 * Before Simperium merges a remote change into the note the pane shows, its thread waits for the main thread to read
 * the editor. When the main thread is logging out, the thread goes on once the buckets are empty. These tests log out
 * by every way the app has while Simperium's own Channel waits with three changes: one to the open note, one to a note
 * edited shortly before, of which Simperium keeps a copy that a logout doesn't clear, and a note made on another
 * device. None may bring anything of the old account back: BackgroundWrites discards their writes. The production
 * Simplenote application runs, as in [LogoutWithWaitingSavesTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletLogoutDuringRemoteChangeTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>
    private lateinit var channel: Channel
    private var settingsController: ActivityController<PreferencesActivity>? = null

    @Before
    fun openNotesAndConnect() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        saveNote(OPEN_KEY, OPEN_CONTENT, minutesAgo = 1)
        saveNote(OTHER_KEY, OTHER_CONTENT, minutesAgo = 2)
        waitUntil("the notes are stored") {
            storedContent(OPEN_KEY) == OPEN_CONTENT && storedContent(OTHER_KEY) == OTHER_CONTENT
        }
        markSynced(OPEN_KEY)
        markSynced(OTHER_KEY)
        settle()

        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the pane shows the open note") { editor()?.plainTextContent == OPEN_CONTENT }
        settle()
        connect()
        edit(OPEN_KEY)
        edit(OTHER_KEY)
        settle()
        assertTrue(editor()!!.plainTextContent.endsWith(EDIT))
    }

    @After
    fun closeNotes() {
        // Its thread waits for changes for good, and holds the application.
        if (::channel.isInitialized) {
            processor()?.interrupt()
        }
        runCatching { settingsController?.pause()?.stop()?.destroy() }
        runCatching { controller.pause().stop().destroy() }
        SettingsRobot.reset()
    }

    @Test
    fun loggingOutFromSettingsKeepsWaitingChangesOut() {
        controller.pause()
        SettingsRobot.startDrawing()
        val settings = Robolectric.buildActivity(PreferencesActivity::class.java).setup()
        settingsController = settings
        SettingsRobot.answerUnsyncedNotesCheck(settings.get(), hasUnsyncedNotes = true)

        assertNothingComesBackAfter {
            val dialog = SettingsRobot.latestDialog()
            assertEquals(application.getString(R.string.log_out_anyway), dialog.label(DialogButton.POSITIVE))
            dialog.tap(DialogButton.POSITIVE)
        }
        assertTrue(settings.get().isFinishing)
    }

    @Test
    fun loggingOutFromTheAlreadyLoggedInDialogKeepsWaitingChangesOut() {
        ReflectionHelpers.callInstanceMethod<Unit>(controller.get(), "showUnsyncedNotesDialog")

        assertNothingComesBackAfter { tapLogOutAnyway() }
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun loggingOutAfterARejectedLoginKeepsWaitingChangesOut() {
        // What Simperium does when the server refuses the token.
        application.mSimperium.user.status = User.Status.NOT_AUTHORIZED
        waitUntil("the warning shows") { ShadowDialog.getLatestDialog()?.isShowing == true }

        assertNothingComesBackAfter { tapLogOutAnyway() }
        assertTrue(ReflectionHelpers.getField(controller.get(), "mIsLoginScreenOpen"))
    }

    @Test
    fun loggingOutToResetThePasscodeKeepsWaitingChangesOut() {
        assertNothingComesBackAfter {
            Handler(Looper.getMainLooper()).post {
                SimplenoteAppLock(application).signOutToResetPasscode(controller.get())
            }
        }
    }

    /**
     * [startLogOut] leaves the logout to a message on the main thread. The changes arrive before it runs, so that
     * Simperium's thread waits for the main thread, and the main thread logs out first.
     */
    private fun assertNothingComesBackAfter(startLogOut: () -> Unit) {
        val notes = application.mBuckets.notes
        // Simperium misses a change that arrives just as its thread goes to sleep, until the next one comes.
        waitUntil("Simperium sleeps") { isInProcessor("java.lang.Object", "wait") }
        startLogOut()
        val changes = listOf(remoteChange(OPEN_KEY, 2), remoteChange(OTHER_KEY, 3), remoteNote(ADDED_KEY, 4))
        channel.receiveMessage("c:" + JSONArray(changes))
        waitWithoutTheMainThread("Simperium waits for the editor") { isInProcessor(FutureTask::class.java.name, "get") }
        assertEquals(2, notes.count())

        waitUntil("Simperium went through the changes") { !isInProcessor(PROCESSOR_CLASS, "processRemoteChanges") }
        settle()

        assertFalse("the logout ran", application.mSimperium.user.hasAccessToken())
        assertEquals("notes", 0, notes.count())
        assertFalse("the open note's ghost", notes.containsKey(OPEN_KEY))
        assertFalse("the other note's ghost", notes.containsKey(OTHER_KEY))
        assertFalse("the added note's ghost", notes.containsKey(ADDED_KEY))
        assertFalse("the change version", notes.hasChangeVersion())
    }

    private fun tapLogOutAnyway() {
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val button = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        assertEquals(application.getString(R.string.log_out_anyway), button.text.toString())
        button.performClick()
    }

    // Simperium's own Channel, as after a login that has downloaded the notes, without a server.
    private fun connect() {
        val notes = application.mBuckets.notes
        val serializer = mock<Channel.Serializer> { on { restore(any()) } doReturn Channel.SerializedQueue() }
        channel = Channel(Executor { it.run() }, "app", "session", notes, serializer, mock())
        notes.setChannel(channel)
        notes.changeVersion = "cv-1"
        application.mSimperium.user.accessToken = "token"
        application.mSimperium.user.status = User.Status.AUTHORIZED
        channel.onConnect()
        channel.start()
        assertTrue(channel.haveCompleteIndex())
    }

    private fun edit(key: String) {
        if (key == OPEN_KEY) {
            editor()!!.append(EDIT)
            pane().saveNoteNow()
        } else {
            application.mBuckets.notes.get(key).apply { content += EDIT }.save()
        }
        waitUntil("the edit is stored") { storedContent(key)?.endsWith(EDIT) == true }
    }

    // Another device put HEADING above the text that was synced last.
    private fun remoteChange(key: String, version: Int): JSONObject {
        val synced = if (key == OPEN_KEY) OPEN_CONTENT else OTHER_CONTENT
        val from = JSONObject().put(Note.CONTENT_PROPERTY, synced)
        val to = JSONObject().put(Note.CONTENT_PROPERTY, HEADING + synced)
        return JSONObject()
            .put("clientid", "another-device")
            .put("id", key)
            .put("ccids", JSONArray(listOf("change-$key")))
            .put("o", "M")
            .put("sv", 1)
            .put("ev", 2)
            .put("cv", "cv-$version")
            .put("v", JSONDiff.diff(from, to).getJSONObject(JSONDiff.DIFF_VALUE_KEY))
    }

    // A note made on another device: a change without a version to start from.
    private fun remoteNote(key: String, version: Int): JSONObject = JSONObject()
        .put("clientid", "another-device")
        .put("id", key)
        .put("ccids", JSONArray(listOf("change-$key")))
        .put("o", "M")
        .put("ev", 1)
        .put("cv", "cv-$version")
        .put(
            "v",
            JSONObject().put(Note.CONTENT_PROPERTY, JSONObject().put("o", "+").put("v", "Note from another device"))
        )

    // The thread the channel handles changes on, null until it has any.
    private fun processor(): Thread? =
        ReflectionHelpers.getField(ReflectionHelpers.getField(channel, "mChangeProcessor"), "mThread")

    private fun isInProcessor(className: String, methodName: String): Boolean =
        processor()?.stackTrace.orEmpty().any { it.className == className && it.methodName == methodName }

    // What the first sync of a note leaves behind: its stored copy is the server's first version.
    private fun markSynced(key: String) {
        val bucket = application.mBuckets.notes
        val synced = JSONObject(bucket.get(key).properties.toString())
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore").saveGhost(bucket, Ghost(key, 1, synced))
    }

    private fun saveNote(key: String, content: String, minutesAgo: Int) {
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = content
        note.creationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -minutesAgo) }
        note.modificationDate = note.creationDate
        note.save()
    }

    private fun pane(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun editor(): SimplenoteEditText? = ReflectionHelpers.getField(pane(), "mContentEditText")

    // Null until the bucket's background store has written the note.
    private fun storedContent(key: String): String? =
        runCatching { application.mBuckets.notes.get(key).content }.getOrNull()

    // Lets the list query, a selection it triggers, the pane's note load and a pending autosave run.
    private fun settle() = RobolectricTestSync.settle(SETTLE_TIME)

    private fun waitUntil(what: String, condition: () -> Boolean) = waitFor(what, ::idle, condition)

    private fun waitWithoutTheMainThread(what: String, condition: () -> Boolean) = waitFor(what, {}, condition)

    private fun waitFor(what: String, beforeEachCheck: () -> Unit, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            beforeEachCheck()
            if (condition()) {
                return
            }

            Thread.sleep(20)
        }

        val thread = if (::channel.isInitialized) processor() else null
        val frames = thread?.stackTrace.orEmpty().take(6).joinToString { "${it.className}.${it.methodName}" }
        throw AssertionError("Timed out waiting until $what. Simperium's thread: ${thread?.state} in $frames")
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private val SETTLE_TIME = Duration.ofMillis(12_500)
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val PROCESSOR_CLASS = "com.simperium.client.Channel\$ChangeProcessor"
        private const val OPEN_KEY = "logout-open-note"
        private const val OTHER_KEY = "logout-other-note"
        private const val ADDED_KEY = "logout-added-note"
        private const val OPEN_CONTENT = "Open note"
        private const val OTHER_CONTENT = "Other note"
        private const val HEADING = "Heading from another device\n"
        private const val EDIT = ", edited here"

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
    }
}
