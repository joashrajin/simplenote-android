package com.automattic.simplenote

import android.os.Looper
import android.widget.EditText
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.User
import dagger.hilt.android.EntryPointAccessors
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.reset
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A rejected login on a large screen, with the real two-pane editor and notes bucket. Text typed in the pane, before
 * the rejection or while the unsynced-notes check runs, counts as unsynced, and so does a tag added in the pane while
 * the check runs: the warning shows and nothing is deleted.
 * The production Simplenote application runs, because the editor loads its notes from the application's notes
 * bucket. Robolectric's Bouncy Castle refuses version 1 BKS key stores unless told otherwise, and the Simperium client
 * loads one for its pinned certificates. The note list's session is a mock, so the real client has no token and its
 * buckets do not try to connect.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletRejectedLoginTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>
    private lateinit var authUtils: MockedStatic<AuthUtils>

    private val rejectedUser = mock<User> {
        on { status } doReturn User.Status.NOT_AUTHORIZED
        on { hasAccessToken() } doReturn true
        on { email } doReturn "user@example.com"
    }
    private val rejectedSession = mock<Simperium> { on { user } doReturn rejectedUser }

    @Before
    fun storeSyncedNotes() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        saveNote(OPEN_KEY, OPEN_CONTENT, minutesAgo = 1)
        saveNote(OTHER_KEY, OTHER_CONTENT, minutesAgo = 2)
        // Bucket.sync stores in the background, and the list only sees notes once they are stored.
        waitUntil("the notes are stored") {
            application.mBuckets.notes.count() == 2 &&
                storedContent(OPEN_KEY) == OPEN_CONTENT &&
                storedContent(OTHER_KEY) == OTHER_CONTENT
        }
        markSynced(OPEN_KEY)
        markSynced(OTHER_KEY)
        settle()
        authUtils = mockStatic(AuthUtils::class.java)
    }

    @After
    fun closeNotes() {
        // These come first, as a setup that failed leaves authUtils unset.
        reset(rejectedUser, rejectedSession)
        runCatching { controller.pause().stop().destroy() }
        if (::authUtils.isInitialized) {
            authUtils.close()
        }
    }

    @Test
    fun textTypedInThePaneBeforeTheRejectionGetsTheWarning() {
        openNotes()
        editor().setText(TYPED_CONTENT)

        rejectLogin()
        waitUntil("the warning shows") { isWarningShowing() }

        assertNothingDeleted()
    }

    @Test
    fun textTypedInThePaneWhileTheCheckRunsGetsTheWarning() {
        openNotes()

        rejectLoginAndHoldTheAnswer()
        editor().setText(TYPED_CONTENT)
        waitUntil("the warning shows") { isWarningShowing() }

        assertNothingDeleted()
    }

    @Test
    fun aTagAddedInThePaneWhileTheCheckRunsGetsTheWarning() {
        openNotes()

        rejectLoginAndHoldTheAnswer()
        pane().onTagAdded(ADDED_TAG)
        waitUntil("the warning shows") { isWarningShowing() }

        settle()
        authUtils.verify({ AuthUtils.logOut(any()) }, never())
        assertEquals(2, application.mBuckets.notes.count())
        assertEquals(OPEN_CONTENT, storedContent(OPEN_KEY))
        assertTrue(application.mBuckets.notes.get(OPEN_KEY).tags.contains(ADDED_TAG))
    }

    @Test
    fun aTagSavedBeforeTheBucketTellsOfItGetsTheWarning() {
        openNotes()
        rejectLoginAndHoldTheAnswer()

        val release = CountDownLatch(1)
        val queueHeard = holdSaveReportsAfterTheQueue(release)
        try {
            pane().onTagAdded(ADDED_TAG)
            assertTrue(queueHeard.await(5, TimeUnit.SECONDS))
            waitUntil("the warning shows") { isWarningShowing() }
        } finally {
            release.countDown()
        }

        settle()
        authUtils.verify({ AuthUtils.logOut(any()) }, never())
        assertTrue(application.mBuckets.notes.get(OPEN_KEY).tags.contains(ADDED_TAG))
    }

    @Test
    fun aTrashStillUnderWayWhenTheCheckAnswersGetsTheWarning() {
        openNotes()
        val repositoryThread = rejectLoginAndHoldTheAnswer()

        // The write is called, and has not read its note when the check answers.
        repositoryThread.isHolding = true
        controller.get().trashNote(OTHER_KEY, true)
        repositoryThread.isHolding = false
        idle()

        authUtils.verify({ AuthUtils.logOut(any()) }, never())
        repositoryThread.release()
        waitUntil("the warning shows") { isWarningShowing() }

        settle()
        authUtils.verify({ AuthUtils.logOut(any()) }, never())
        assertTrue(application.mBuckets.notes.get(OTHER_KEY).isDeleted)
    }

    // The queue hears of a save first, and every other listener after it only once [release] is counted down.
    private fun holdSaveReportsAfterTheQueue(release: CountDownLatch): CountDownLatch {
        val listeners = ReflectionHelpers.getField<MutableSet<Bucket.OnSaveObjectListener<Note>>>(
            application.mBuckets.notes,
            "onSaveListeners",
        )
        val queue = synchronized(listeners) { listeners.single { it.javaClass.simpleName == "NoteWriteQueue" } }
        val queueHeard = CountDownLatch(1)
        listeners.remove(queue)
        // The bucket tells a copy of its set, which starts with the lowest hash code.
        listeners.add(object : Bucket.OnSaveObjectListener<Note> {
            override fun hashCode() = 0

            override fun onSaveObject(bucket: Bucket<Note>?, note: Note?) {
                queue.onSaveObject(bucket, note)
                queueHeard.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        })
        return queueHeard
    }

    private fun holdableRepositoryThread(): HoldableDispatcher {
        val repository = EntryPointAccessors
            .fromApplication(application, NotesRepositoryEntryPoint::class.java)
            .notesRepository()
        return HoldableDispatcher().also { ReflectionHelpers.setField(repository, "ioDispatcher", it) }
    }

    private fun assertNothingDeleted() {
        settle()
        authUtils.verify({ AuthUtils.logOut(any()) }, never())
        assertEquals(2, application.mBuckets.notes.count())
        assertEquals(TYPED_CONTENT, storedContent(OPEN_KEY))
        assertEquals(OPEN_KEY, paneKey())
        assertEquals(TYPED_CONTENT, editor().text.toString())
    }

    /**
     * Returns once the check has read every note, with its answer waiting for the main thread. The check is held back
     * until its caller has suspended: one that ended before that would be answered, and log out, inside [rejectLogin].
     */
    private fun rejectLoginAndHoldTheAnswer(): HoldableDispatcher {
        val repositoryThread = holdableRepositoryThread()
        repositoryThread.isHolding = true
        rejectLogin()
        assertTrue(repositoryThread.heldCount > 0)
        repositoryThread.release()
        RobolectricTestSync.awaitQuiet(runMainLooper = false)
        return repositoryThread
    }

    private fun rejectLogin() {
        val activity = controller.get()
        activity.mSimperium = rejectedSession
        activity.onUserStatusChange(User.Status.NOT_AUTHORIZED)
    }

    private fun isWarningShowing(): Boolean = ShadowDialog.getShownDialogs().any { it.isShowing }

    private fun openNotes() {
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the pane shows the open note") { paneKey() == OPEN_KEY && editor().text.toString() == OPEN_CONTENT }
        settle()
        assertTrue(ShadowDialog.getShownDialogs().none { it.isShowing })
    }

    // What the first sync of a note leaves behind: its stored copy is the server's, so the note is not unsynced.
    private fun markSynced(key: String) {
        val bucket = application.mBuckets.notes
        val synced = JSONObject(bucket.get(key).properties.toString())
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore")
            .saveGhost(bucket, Ghost(key, 1, synced))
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

    private fun editor(): EditText = ReflectionHelpers.getField(pane(), "mContentEditText")

    private fun paneKey(): String? = ReflectionHelpers.getField<Note?>(pane(), "mNote")?.simperiumKey

    // Null until the bucket's background store has written the note.
    private fun storedContent(key: String): String? =
        runCatching { application.mBuckets.notes.get(key).content }.getOrNull()

    // Lets the list query, a selection it triggers and the pane's note load run on their background threads.
    private fun settle() = RobolectricTestSync.settle(SETTLE_TIME)

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) {
                return
            }

            Thread.sleep(20)
        }

        throw AssertionError("Timed out waiting until $what")
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private val SETTLE_TIME = Duration.ofMillis(12_500)
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val ADDED_TAG = "added-during-check"
        private const val OPEN_KEY = "tablet-rejected-login-open-note"
        private const val OTHER_KEY = "tablet-rejected-login-other-note"
        private const val OPEN_CONTENT = "Open note"
        private const val OTHER_CONTENT = "Other note"
        private const val TYPED_CONTENT = "Open note, typed in the pane"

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
