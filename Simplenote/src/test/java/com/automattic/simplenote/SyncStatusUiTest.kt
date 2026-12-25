package com.automattic.simplenote

import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumSyncStatusRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.screenshottest.ScreenshotSyncStatusRepository
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.simperium.Simperium
import com.simperium.android.AndroidClient
import com.simperium.android.AsyncAuthClient
import com.simperium.client.Bucket
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import org.wordpress.passcodelock.AppLockManager
import java.util.Calendar
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SyncStatusUiTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var syncTimes: SyncTimes<Note>
    private lateinit var syncRepository: ScreenshotSyncStatusRepository
    private val bucket = mock<Bucket<Note>>()
    private var userStatus = User.Status.AUTHORIZED
    private var storedNote: Note? = null
    private var hasToken = true
    private var realRepository: SimperiumSyncStatusRepository? = null
    private var testScope: TestScope? = null

    @Before
    fun setUp() {
        AppLockManager.getInstance().setCurrentAppLock(
            SimplenoteAppLock(ApplicationProvider.getApplicationContext()),
        )
        syncTimes = SyncTimes(emptyMap())
        syncRepository = ScreenshotSyncStatusRepository(syncTimes, initialOnline = true)
        ScreenshotDataOverrides.noteSyncTimes = syncTimes
        ScreenshotDataOverrides.syncStatusRepository = syncRepository
        val authorizedUser = mock<User> {
            on { status } doAnswer { userStatus }
            on { hasAccessToken() } doAnswer { hasToken }
            on { email } doReturn "user@example.com"
        }
        ScreenshotDataOverrides.simperium = mock<Simperium> {
            on { user } doReturn authorizedUser
        }
    }

    @After
    fun tearDown() {
        ScreenshotDataOverrides.noteSyncTimes = null
        ScreenshotDataOverrides.syncStatusRepository = null
        ScreenshotDataOverrides.simperium = null
        ScreenshotDataOverrides.notesRepository = null
        NoteListAdapter.setDiffExecutorForTesting(null)
        realRepository?.close()
        testScope = null
    }

    @Test
    fun notesActivityBannerHiddenWhenOnlineAndSyncedAndShowsCollapsibleOfflineBanner() {
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                shadowOf(Looper.getMainLooper()).idle()
                val banner = activity.findViewById<View>(R.id.sync_status_banner)
                val header = activity.findViewById<View>(R.id.sync_status_banner_header)
                val text = activity.findViewById<TextView>(R.id.sync_status_banner_text)
                val details = activity.findViewById<TextView>(R.id.sync_status_banner_details)

                assertEquals(View.GONE, banner.visibility)

                // Go offline with 2 pending notes.
                syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("n1", "n2"))
                syncRepository.setOnline(false)
                shadowOf(Looper.getMainLooper()).idle()

                assertEquals(View.VISIBLE, banner.visibility)
                assertEquals("Offline · 2 notes waiting to sync", text.text.toString())
                assertEquals(View.GONE, details.visibility)

                // Tapping banner expands details.
                header.performClick()
                assertEquals(View.VISIBLE, details.visibility)
                assertEquals(
                    activity.getString(R.string.sync_banner_offline_details),
                    details.text.toString(),
                )

                // Reconnect while notes still syncing updates banner to Syncing.
                syncRepository.setOnline(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(View.VISIBLE, banner.visibility)
                assertEquals("Syncing · 2 notes", text.text.toString())

                // Completing sync hides the banner automatically.
                syncTimes.bucketListener.onLocalQueueChange(bucket, emptySet())
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(View.GONE, banner.visibility)
            }
        }
    }

    @Test
    fun noteEditorChipReflectsOfflineSyncingSyncedAndOpensInfoSheetOnTap() {
        val sampleNote = Note("editor-note-1").apply {
            content = "Train notes"
            creationDate = Calendar.getInstance()
            modificationDate = Calendar.getInstance()
        }
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun getNote(key: String): Note? =
                if (key == sampleNote.simperiumKey) sampleNote else null

            override suspend fun getStoredNote(key: String): Note? = note(key, isModified = false)
        }

        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java).apply {
            putExtra(NoteEditorFragment.ARG_ITEM_ID, sampleNote.simperiumKey)
        }

        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create().start().resume()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()
            val chip = activity.findViewById<View>(R.id.editor_sync_status_chip)
            val chipText = activity.findViewById<TextView>(R.id.editor_sync_status_text)

            // Hidden when online and synced.
            assertEquals(View.GONE, chip.visibility)

            // Offline shows Offline chip.
            syncRepository.setOnline(false)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.VISIBLE, chip.visibility)
            assertEquals(activity.getString(R.string.sync_chip_offline), chipText.text.toString())

            // Reconnecting while note has pending edits shows Syncing chip.
            syncTimes.bucketListener.onLocalQueueChange(bucket, setOf(sampleNote.simperiumKey))
            syncRepository.setOnline(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.VISIBLE, chip.visibility)
            assertEquals(activity.getString(R.string.sync_chip_syncing), chipText.text.toString())

            // Tapping the chip opens InfoBottomSheetDialog.
            chip.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val infoDialog = activity.supportFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG)
            assertNotNull(infoDialog)

            // Completing sync transitions chip to Synced.
            syncTimes.bucketListener.onLocalQueueChange(bucket, emptySet())
            syncTimes.bucketListener.onSyncObject(bucket, sampleNote.simperiumKey)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.VISIBLE, chip.visibility)
            assertEquals(activity.getString(R.string.sync_chip_synced), chipText.text.toString())
        } finally {
            controller.stop().destroy()
        }
    }

    @Test
    fun aQuickSaveShowsNoBannerUntilItHasWaited() {
        ScreenshotDataOverrides.syncStatusRepository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
        )
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val banner = activity.findViewById<View>(R.id.sync_status_banner)
                shadowOf(Looper.getMainLooper()).idle()

                syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("n1"))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(View.GONE, banner.visibility)

                shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
                assertEquals(View.VISIBLE, banner.visibility)
            }
        }
    }

    @Test
    fun theBannerTextIsAnnouncedOnlyWhenItChanges() {
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val text = activity.findViewById<TextView>(R.id.sync_status_banner_text)
                syncRepository.setOnline(false)
                syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("n1", "n2"))
                shadowOf(Looper.getMainLooper()).idle()
                var changes = 0
                text.doAfterTextChanged { changes++ }

                // Other notes, so a new state with the same words.
                syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("n3", "n4"))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(0, changes)

                syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("n3"))
                shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
                assertEquals(1, changes)
                // Only the count is new, so it is not read out.
                assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, text.accessibilityLiveRegion)

                syncRepository.setOnline(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(2, changes)
                assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, text.accessibilityLiveRegion)
            }
        }
    }

    @Test
    fun noteListAdapterShowsPendingSyncIconOnlyForUnsyncedNotesAndDoesNotReuseActivatedPayload() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        val context = androidx.appcompat.view.ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_Simplestyle,
        )
        val listener = object : NoteListAdapter.Listener {
            override fun onNoteClick(item: NoteListItem, position: Int) = Unit
            override fun onNoteLongClick(item: NoteListItem, position: Int): Boolean = false
            override fun onNoteSecondaryClick(view: View, item: NoteListItem, position: Int) = Unit
        }
        val adapter = NoteListAdapter(context, listener)
        val parent = android.widget.FrameLayout(context)
        val config = NoteListDisplayConfig(
            isSearching = false,
            searchSnapshot = null,
            isCondensed = false,
            titleFontSize = 16,
            previewFontSize = 14,
            sortOrder = 0,
        )
        val item = NoteListItem(simperiumKey = "n1", title = "Road trip", contentPreview = "Pack snacks")

        val pendingRow = NoteListRow(item, config, isActivated = false, isPendingSync = true)
        val syncedRow = NoteListRow(item, config, isActivated = false, isPendingSync = false)

        // DiffUtil must not return PAYLOAD_ACTIVATED when isPendingSync changes.
        assertNull(NoteListAdapter.DIFF_CALLBACK.getChangePayload(pendingRow, syncedRow.copy(isActivated = true)))

        adapter.submitList(listOf(pendingRow))
        shadowOf(Looper.getMainLooper()).idle()
        val holder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holder, 0)
        assertEquals(View.VISIBLE, holder.itemView.findViewById<View>(R.id.note_status).visibility)
        assertEquals(View.VISIBLE, holder.itemView.findViewById<ImageView>(R.id.note_pending_sync).visibility)

        adapter.submitList(listOf(syncedRow))
        shadowOf(Looper.getMainLooper()).idle()
        adapter.onBindViewHolder(holder, 0)
        assertEquals(View.GONE, holder.itemView.findViewById<ImageView>(R.id.note_pending_sync).visibility)
        assertEquals(View.GONE, holder.itemView.findViewById<View>(R.id.note_status).visibility)
    }

    @Test
    fun theEditorSaysSyncedOnlyOnceTheServerHasTakenTheChange() = inEditor("sent-note") { activity, chip, label ->
        val synced = activity.getString(R.string.sync_chip_synced)
        val pending = activity.getString(R.string.sync_status_pending)

        // Accepted: the time arrives just after the key leaves the queue.
        queue("sent-note")
        queue()
        assertNotEquals(synced, label.text.toString())
        syncTimes.bucketListener.onSyncObject(bucket, "sent-note")
        idle()
        assertEquals(synced, label.text.toString())

        // Refused: it leaves the queue, no time follows and the note still differs from the server's copy.
        storedNote = note("sent-note", isModified = true)
        queue("sent-note")
        queue()
        assertNotEquals(synced, label.text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals(View.VISIBLE, chip.visibility)
        assertEquals(pending, label.text.toString())
    }

    @Test
    fun theEditorDoesNotSayPendingWhenThereWasNothingToSend() = inEditor("same-note") { activity, _, label ->
        storedNote = note("same-note", isModified = false)
        queue("same-note")
        queue()
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals(activity.getString(R.string.sync_chip_synced), label.text.toString())
    }

    @Test
    fun theEditorHidesItsChipWhenTheNoteIsRemovedElsewhere() = inEditor("removed-note") { _, chip, _ ->
        syncRepository.setOnline(false)
        queue("removed-note")
        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.REMOVE, "removed-note")
        storedNote = null
        syncRepository.setOnline(true)
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals(View.GONE, chip.visibility)
    }

    @Test
    fun theEditorSaysPendingWhileTheLoginIsRejected() {
        userStatus = User.Status.NOT_AUTHORIZED
        inEditor("held-note") { activity, chip, label ->
            queue("held-note")
            assertEquals(View.VISIBLE, chip.visibility)
            assertEquals(activity.getString(R.string.sync_status_pending), label.text.toString())
        }
    }

    @Test
    fun theEditorStopsSayingSyncingWhenTheLoginIsRejected() = inEditor("late-note") { activity, _, label ->
        queue("late-note")
        assertEquals(activity.getString(R.string.sync_chip_syncing), label.text.toString())

        userStatus = User.Status.NOT_AUTHORIZED
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertEquals(activity.getString(R.string.sync_status_pending), label.text.toString())
    }

    @Test
    fun aQueueEmptiedByLoggingOutIsNotShownAsSynced() = inEditor("held-note") { _, chip, _ ->
        queue("held-note")
        assertEquals(View.VISIBLE, chip.visibility)
        userStatus = User.Status.NOT_AUTHORIZED
        queue()
        assertEquals(View.GONE, chip.visibility)
    }

    @Test
    fun theBannerSaysPendingWhileTheLoginIsRejected() {
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun hasUnsyncedNotes(): Boolean = true
        }
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val banner = activity.findViewById<View>(R.id.sync_status_banner)
                val header = activity.findViewById<View>(R.id.sync_status_banner_header)
                val text = activity.findViewById<TextView>(R.id.sync_status_banner_text)
                val chevron = activity.findViewById<View>(R.id.sync_status_banner_chevron)
                queue("n1")
                assertEquals("Syncing · 1 note", text.text.toString())

                userStatus = User.Status.NOT_AUTHORIZED
                activity.onUserStatusChange(userStatus)
                idle()
                val prompt = ShadowDialog.getLatestDialog() as AlertDialog
                prompt.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
                idle()
                assertEquals(View.VISIBLE, banner.visibility)
                assertEquals(activity.getString(R.string.sync_status_pending), text.text.toString())
                assertEquals(View.GONE, chevron.visibility)
                assertFalse(header.isClickable)

                userStatus = User.Status.AUTHORIZED
                activity.onUserStatusChange(userStatus)
                idle()
                assertEquals("Syncing · 1 note", text.text.toString())
                assertTrue(header.isClickable)
            }
        }
    }

    @Test
    fun aRowIsMarkedOnlyOnceItsChangeHasWaited() {
        ScreenshotDataOverrides.syncStatusRepository = SimperiumSyncStatusRepository(
            noteSyncTimes = syncTimes,
            initialNetworkAvailable = true,
            registerNetworkCallback = null,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
        )
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val fragment = listWith(activity, "n1")
                queue("n1")
                assertEquals(emptyList<String>(), fragment.marked())

                shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
                assertEquals(listOf("n1"), fragment.marked())
            }
        }
    }

    @Test
    fun aBacklogResubmitsTheRowsAtMostEveryHalfSecond() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val fragment = listWith(activity, "n1", "n2", "n3")
                queue("n1", "n2", "n3")
                queue("n2", "n3")
                queue("n3")
                assertEquals(listOf("n1", "n2", "n3"), fragment.marked())

                shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
                assertEquals(listOf("n3"), fragment.marked())
            }
        }
    }

    @Test
    fun aBacklogChangesTheBannerCountEveryFewSecondsAndIsCurrentAfterAStop() {
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            var changes = 0
            lateinit var text: TextView
            scenario.onActivity { activity ->
                text = activity.findViewById(R.id.sync_status_banner_text)
                queue("n1", "n2", "n3", "n4")
                text.doAfterTextChanged { changes++ }
                queue("n1", "n2", "n3")
                queue("n1", "n2")
                assertEquals(0, changes)

                shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
                assertEquals(1, changes)
                assertEquals("Syncing · 2 notes", text.text.toString())
            }
            scenario.moveToState(Lifecycle.State.CREATED)
            queue("n1")
            scenario.moveToState(Lifecycle.State.RESUMED)
            idle()
            assertEquals("Syncing · 1 note", text.text.toString())
        }
    }

    @Test
    fun theSyncingBannerIsReadableAndTallEnoughToTap() {
        ScreenshotHarness.applyStyle(AppStyle.SEPIA, darkMode = false)
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                queue("n1")
                val onSurface = ThemeUtils.getColorFromAttribute(activity, R.attr.colorOnSurface)
                val text = activity.findViewById<TextView>(R.id.sync_status_banner_text)
                val details = activity.findViewById<TextView>(R.id.sync_status_banner_details)
                assertEquals(onSurface, text.currentTextColor)
                assertEquals(onSurface, details.currentTextColor)
                assertEquals(
                    activity.resources.getDimensionPixelSize(R.dimen.minimum_target),
                    activity.findViewById<View>(R.id.sync_status_banner_header).minimumHeight,
                )
            }
        }
    }

    @Test
    fun theSyncingChipIsReadableAndTallEnoughToTap() {
        ScreenshotHarness.applyStyle(AppStyle.SEPIA, darkMode = false)
        inEditor("sepia-note") { activity, chip, label ->
            queue("sepia-note")
            assertEquals(ThemeUtils.getColorFromAttribute(activity, R.attr.colorOnSurface), label.currentTextColor)
            assertEquals(activity.resources.getDimensionPixelSize(R.dimen.minimum_target), chip.minimumHeight)
        }
    }

    @Test
    fun withoutAnAccountNothingIsShownAsWaitingToSync() {
        useRealRepository(isSignedIn = false, "n1")
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val fragment = listWith(activity, "n1")
                pastTheSyncingDelay()
                assertEquals(emptyList<String>(), fragment.drawnAndMarked())
                assertEquals(View.GONE, activity.findViewById<View>(R.id.sync_status_banner).visibility)
            }
        }
    }

    @Test
    fun withoutAnAccountThereIsNoOfflineStateEither() {
        goOffline()
        useRealRepository(isSignedIn = false, "n1")
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val fragment = listWith(activity, "n1")
                idle()
                assertEquals(emptyList<String>(), fragment.drawnAndMarked())
                assertEquals(View.GONE, activity.findViewById<View>(R.id.sync_status_banner).visibility)
            }
        }
        inEditor("n1", stored = note("n1", isModified = true)) { _, chip, _ ->
            pastTheSyncingDelay()
            assertEquals(View.GONE, chip.visibility)
        }
    }

    @Test
    fun withoutAnAccountTheEditorHasNoChipAndInfoNoSyncRow() {
        useRealRepository(isSignedIn = false, "n1")
        inEditor("n1", stored = note("n1", isModified = true)) { activity, chip, _ ->
            pastTheSyncingDelay()
            assertEquals(View.GONE, chip.visibility)
            assertNull(activity.infoSyncTime("n1"))
        }
    }

    @Test
    fun withoutAnAccountInfoStillShowsTheLastSyncTime() {
        syncTimes.bucketListener.onSyncObject(bucket, "n1")
        useRealRepository(isSignedIn = false, "n1")
        inEditor("n1", stored = note("n1", isModified = true)) { activity, _, _ ->
            assertEquals(
                DateTimeUtils.getDateTextString(activity, syncTimes.getLastSyncTime("n1")!!),
                activity.infoSyncTime("n1"),
            )
        }
    }

    @Test
    fun aRejectedLoginStillShowsWhatIsWaiting() {
        goOffline()
        userStatus = User.Status.NOT_AUTHORIZED
        useRealRepository(isSignedIn = true, "n1")
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        inEditor("n1", stored = note("n1", isModified = true)) { activity, chip, label ->
            assertEquals(View.VISIBLE, chip.visibility)
            assertEquals(activity.getString(R.string.sync_chip_offline), label.text.toString())
            assertEquals(activity.getString(R.string.sync_status_offline_pending), activity.infoSyncTime("n1"))
        }
    }

    @Test
    fun aLoginThatIsRequiredAndGoneStillShowsWhatIsWaiting() {
        goOffline()
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext()).edit()
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, true)
            .commit()
        useRealRepository(isSignedIn = false, "n1")

        assertEquals(setOf("n1"), realRepository!!.syncState.value.markedNoteKeys)
        assertTrue(realRepository!!.syncState.value.shouldShowBanner)
    }

    @Test
    fun signingInWhileTheListIsOpenStartsTheStatus() {
        useRealRepository(isSignedIn = false, "n1")
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ActivityScenario.launch(NotesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val fragment = listWith(activity, "n1")
                val banner = activity.findViewById<View>(R.id.sync_status_banner)
                pastTheSyncingDelay()
                assertEquals(emptyList<String>(), fragment.drawnAndMarked())
                assertEquals(View.GONE, banner.visibility)

                signIn()
                pastTheSyncingDelay()

                waitFor("the banner") { banner.visibility == View.VISIBLE }
                waitFor("the row icon") { fragment.marked() == listOf("n1") }
            }
        }
    }

    // The app's own repository, which reads the stored login itself.
    private fun useRealRepository(isSignedIn: Boolean, vararg unsynced: String) {
        hasToken = isSignedIn
        if (isSignedIn) signIn() else if (userStatus == User.Status.AUTHORIZED) userStatus = User.Status.UNKNOWN
        queue(*unsynced)
        // A first launch would make the account required. The old mode without one is long past that.
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .commit()
        val scope = TestScope(StandardTestDispatcher())
        testScope = scope
        realRepository = SimperiumSyncStatusRepository(ApplicationProvider.getApplicationContext(), syncTimes, scope)
        scope.testScheduler.runCurrent()
        ScreenshotDataOverrides.syncStatusRepository = realRepository
    }

    private fun signIn() {
        hasToken = true
        AndroidClient.sharedPreferences(ApplicationProvider.getApplicationContext()).edit()
            .putString(AsyncAuthClient.USER_ACCESS_TOKEN_PREFERENCE, "test-token")
            .commit()
    }

    private fun goOffline() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun pastTheSyncingDelay() {
        testScope?.let {
            it.testScheduler.advanceTimeBy(SimperiumSyncStatusRepository.SYNCING_DELAY_MILLIS + 1)
            it.testScheduler.runCurrent()
        }
        idle()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            assertTrue("Never saw $what", System.nanoTime() < deadline)
            testScope?.testScheduler?.runCurrent()
            idle()
            if (condition()) return
            Thread.sleep(2)
        }
    }

    // Null when the Info sheet has no sync row.
    private fun NoteEditorActivity.infoSyncTime(key: String): String? {
        val note = Note(key).apply {
            content = "Train notes"
            creationDate = Calendar.getInstance()
            modificationDate = Calendar.getInstance()
        }
        val sheet = InfoBottomSheetDialog()
        sheet.show(supportFragmentManager, note)
        idle()
        val view = sheet.dialog!!
        val row = view.findViewById<View>(R.id.date_time_synced_layout)
        val text = view.findViewById<TextView>(R.id.date_time_synced).text.toString()
        val result = text.takeIf { row.visibility == View.VISIBLE }
        sheet.dismiss()
        idle()
        return result
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun queue(vararg keys: String) {
        syncTimes.bucketListener.onLocalQueueChange(bucket, keys.toSet())
        idle()
    }

    @Test
    fun anEditorOpenedOnARefusedChangeNeverSaysSynced() = inEditor(
        "refused-note",
        stored = note("refused-note", isModified = true),
    ) { activity, chip, label ->
        val pending = activity.getString(R.string.sync_status_pending)
        assertEquals(View.VISIBLE, chip.visibility)
        assertEquals(pending, label.text.toString())

        syncRepository.setOnline(false)
        idle()
        syncRepository.setOnline(true)
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals(View.VISIBLE, chip.visibility)
        assertEquals(pending, label.text.toString())
    }

    @Test
    fun aRefusedChangeStillSaysPendingOnceTheLoginIsRejected() {
        userStatus = User.Status.NOT_AUTHORIZED
        inEditor("refused-note", stored = note("refused-note", isModified = true)) { activity, chip, label ->
            assertEquals(View.VISIBLE, chip.visibility)
            assertEquals(activity.getString(R.string.sync_status_pending), label.text.toString())
        }
    }

    @Test
    fun anotherDevicesEditDoesNotMakeARefusedChangeSynced() = inEditor("refused-note") { activity, chip, label ->
        storedNote = note("refused-note", isModified = true)
        queue("refused-note")
        queue()
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)

        syncTimes.bucketListener.onNetworkChange(bucket, Bucket.ChangeType.MODIFY, "refused-note")
        idle()

        assertEquals(View.VISIBLE, chip.visibility)
        assertEquals(activity.getString(R.string.sync_status_pending), label.text.toString())
    }

    private fun inEditor(
        key: String,
        stored: Note = note(key, isModified = false),
        block: (NoteEditorActivity, View, TextView) -> Unit,
    ) {
        val note = Note(key).apply {
            content = "Train notes"
            creationDate = Calendar.getInstance()
            modificationDate = Calendar.getInstance()
        }
        storedNote = stored
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun getNote(key: String): Note? = note.takeIf { it.simperiumKey == key }
            override suspend fun getStoredNote(key: String): Note? = storedNote
        }
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, key)
        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create().start().resume()
        try {
            val activity = controller.get()
            idle()
            block(
                activity,
                activity.findViewById(R.id.editor_sync_status_chip),
                activity.findViewById(R.id.editor_sync_status_text),
            )
        } finally {
            controller.stop().destroy()
        }
    }

    private fun note(key: String, isModified: Boolean) = mock<Note> {
        on { simperiumKey } doReturn key
        on { differsFromServer() } doReturn isModified
    }

    // The list's own loads would otherwise replace the rows that the test sets.
    private fun listWith(activity: NotesActivity, vararg keys: String): NoteListFragment {
        val fragment = activity.getNoteListFragment()
        val viewModel = ReflectionHelpers.getField<NoteListViewModel>(fragment, "mViewModel")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (ReflectionHelpers.getField<Job?>(viewModel, "refreshJob")?.isCompleted != true) {
            assertTrue("The list never loaded", System.nanoTime() < deadline)
            idle()
        }
        ReflectionHelpers.setField(fragment, "currentItems", keys.map { NoteListItem(it, it, "") })
        return fragment
    }

    // Rows set by listWith are only drawn once something changes, which without an account no mark does.
    private fun NoteListFragment.drawnAndMarked(): List<String> {
        ReflectionHelpers.callInstanceMethod<Unit>(this, "submitAdapterRows")
        idle()
        assertEquals(listOf("n1"), mNotesAdapter.currentList.map { it.item.simperiumKey })
        return marked()
    }

    private fun NoteListFragment.marked() =
        mNotesAdapter.currentList.filter { it.isPendingSync }.map { it.item.simperiumKey }
}
