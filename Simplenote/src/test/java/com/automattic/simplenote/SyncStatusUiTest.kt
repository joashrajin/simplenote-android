package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumSyncStatusRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.screenshottest.ScreenshotSyncStatusRepository
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.Calendar
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AppLockManager

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SyncStatusUiTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var syncTimes: SyncTimes<Note>
    private lateinit var syncRepository: ScreenshotSyncStatusRepository
    private val bucket = mock<Bucket<Note>>()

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
            on { status } doReturn User.Status.AUTHORIZED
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
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1, changes)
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
}
