package com.automattic.simplenote

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.screenshottest.ScreenshotSyncStatusRepository
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.viewmodels.InfoBottomSheetViewModel
import com.automattic.simplenote.viewmodels.ReferenceState
import com.simperium.client.Bucket
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.Calendar
import java.util.TimeZone

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class InfoBottomSheetDialogTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var defaultTimeZone: TimeZone

    @Before
    fun setUp() {
        defaultTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("GMT"))
    }

    @After
    fun tearDown() {
        ScreenshotDataOverrides.noteSyncTimes = null
        ScreenshotDataOverrides.syncStatusRepository = null
        ScreenshotDataOverrides.notesRepository = null
        TimeZone.setDefault(defaultTimeZone)
    }

    @Test
    fun showPopulatesCountsDatesAndHidesSyncedWhenNotSynced() {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val note = sampleNote()
                val dialog = InfoBottomSheetDialog()
                dialog.show(activity.supportFragmentManager, note)

                val shown = activity.supportFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG)
                    as InfoBottomSheetDialog
                val robot = InfoSheetRobot(shown)

                assertEquals("11", robot.characters)
                assertEquals("2", robot.words)
                assertEquals(DateTimeUtils.getDateTextString(activity, note.creationDate), robot.created)
                assertEquals(DateTimeUtils.getDateTextString(activity, note.modificationDate), robot.modified)
                assertNull(robot.synced)
            }
        }
    }

    @Test
    fun syncedRowObservesLivePendingOfflineAndTimestampUpdates() {
        val syncTimes = SyncTimes<Note>(hashMapOf("info-note-1" to calendarAt(2024, Calendar.FEBRUARY, 1, 12, 0)))
        val syncRepository = ScreenshotSyncStatusRepository(syncTimes, initialOnline = false)
        val bucket = mock<Bucket<Note>>()
        syncTimes.bucketListener.onLocalQueueChange(bucket, setOf("info-note-1"))
        ScreenshotDataOverrides.noteSyncTimes = syncTimes
        ScreenshotDataOverrides.syncStatusRepository = syncRepository

        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val note = sampleNote()
                val dialog = InfoBottomSheetDialog()
                dialog.show(activity.supportFragmentManager, note)
                shadowOf(Looper.getMainLooper()).idle()

                val robot = InfoSheetRobot(dialog)

                // Offline + unsynced shows offline pending instead of stale timestamp.
                assertEquals(activity.getString(R.string.sync_status_offline_pending), robot.synced)

                // Reconnecting while still in local queue shows Pending sync.
                syncRepository.setOnline(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(activity.getString(R.string.sync_status_pending), robot.synced)

                // Simperium sync completion updates the row live to the verified timestamp.
                syncTimes.bucketListener.onLocalQueueChange(bucket, emptySet())
                syncTimes.bucketListener.onSyncObject(bucket, "info-note-1")
                shadowOf(Looper.getMainLooper()).idle()
                val expectedTimestamp = DateTimeUtils.getDateTextString(
                    activity,
                    syncTimes.getLastSyncTime("info-note-1"),
                )
                assertEquals(expectedTimestamp, robot.synced)
            }
        }
    }

    @Test
    fun syncedRowSaysPendingWhileTheServerHasNotTakenTheStoredNote() {
        val syncTimes = SyncTimes<Note>(hashMapOf("info-note-1" to calendarAt(2024, Calendar.FEBRUARY, 1, 12, 0)))
        ScreenshotDataOverrides.noteSyncTimes = syncTimes
        ScreenshotDataOverrides.syncStatusRepository =
            ScreenshotSyncStatusRepository(syncTimes, initialOnline = true)
        val refused = mock<Note> { on { differsFromServer() } doReturn true }
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun getStoredNote(key: String): Note? = refused
        }

        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val dialog = InfoBottomSheetDialog()
                dialog.show(activity.supportFragmentManager, sampleNote())
                shadowOf(Looper.getMainLooper()).idle()

                assertEquals(
                    activity.getString(R.string.sync_status_pending),
                    InfoSheetRobot(dialog).synced,
                )
            }
        }
    }

    @Test
    fun referenceStateLoadedPopulatesAndEmptyHidesReferencesAndDismissClearsRequest() {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val note = sampleNote()
                val dialog = InfoBottomSheetDialog()
                dialog.show(activity.supportFragmentManager, note)
                ScreenshotHarness.settle()

                val robot = InfoSheetRobot(dialog)
                val requestId = ReflectionHelpers.getField<Long>(dialog, "referenceRequest")

                val viewModel = ViewModelProvider(activity)[InfoBottomSheetViewModel::class.java]
                val liveData = ReflectionHelpers.getField<androidx.lifecycle.MutableLiveData<ReferenceState>>(
                    viewModel,
                    "_referenceState",
                )

                val refs = listOf(
                    NoteReference(
                        key = "other-note",
                        title = "Linked Note",
                        date = calendarAt(2024, Calendar.MARCH, 1, 10, 0),
                        count = 2,
                    ),
                )
                // Stale request id is ignored.
                liveData.value = ReferenceState.Loaded(requestId + 99, "info-note-1", refs)
                assertFalse(robot.hasReferences())

                // Matching request id renders references.
                liveData.value = ReferenceState.Loaded(requestId, "info-note-1", refs)
                assertEquals(listOf("Linked Note" to subtitle(activity, refs.single())), robot.references())

                // Empty loaded state hides references.
                liveData.value = ReferenceState.Loaded(requestId, "info-note-1", emptyList())
                assertFalse(robot.hasReferences())
                assertEquals(emptyList<Pair<String, String>>(), robot.references())

                dialog.dismissNow()
                assertNull(ReflectionHelpers.getField<String?>(dialog, "noteKey"))
            }
        }
    }

    @Test
    fun tappingReferenceRowDismissesSheetAndOpensLinkedNote() {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val note = sampleNote()
                val dialog = InfoBottomSheetDialog()
                dialog.show(activity.supportFragmentManager, note)
                ScreenshotHarness.settle()

                val requestId = ReflectionHelpers.getField<Long>(dialog, "referenceRequest")
                val viewModel = ViewModelProvider(activity)[InfoBottomSheetViewModel::class.java]
                val liveData = ReflectionHelpers.getField<androidx.lifecycle.MutableLiveData<ReferenceState>>(
                    viewModel,
                    "_referenceState",
                )

                val refs = listOf(
                    NoteReference(
                        key = "other-note",
                        title = "Linked Note",
                        date = calendarAt(2024, Calendar.MARCH, 1, 10, 0),
                        count = 1,
                    ),
                )
                liveData.value = ReferenceState.Loaded(requestId, "info-note-1", refs)
                mockStatic(SimplenoteLinkify::class.java).use { linkify ->
                    InfoSheetRobot(dialog).tapReference("Linked Note")
                    ScreenshotHarness.settle()

                    assertNull(activity.supportFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG))
                    linkify.verify { SimplenoteLinkify.openNote(activity, "other-note") }
                }
            }
        }
    }

    @Test
    fun everyRowShowsItsLabelAndValueAndTheSyncRowComesFirst() {
        val syncTimes = SyncTimes<Note>(hashMapOf("info-note-1" to calendarAt(2024, Calendar.FEBRUARY, 1, 12, 0)))
        ScreenshotDataOverrides.noteSyncTimes = syncTimes
        ScreenshotDataOverrides.syncStatusRepository =
            ScreenshotSyncStatusRepository(syncTimes, initialOnline = false)
        syncTimes.bucketListener.onLocalQueueChange(mock<Bucket<Note>>(), setOf("info-note-1"))

        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val note = sampleNote()
                val dialog = InfoBottomSheetDialog()
                dialog.show(activity.supportFragmentManager, note)
                shadowOf(Looper.getMainLooper()).idle()

                assertEquals(
                    listOf(
                        activity.getString(R.string.synced) to
                            activity.getString(R.string.sync_status_offline_pending),
                        activity.getString(R.string.modified) to
                            DateTimeUtils.getDateTextString(activity, note.modificationDate),
                        activity.getString(R.string.created) to
                            DateTimeUtils.getDateTextString(activity, note.creationDate),
                        activity.getString(R.string.words) to "2",
                        activity.getString(R.string.characters) to "11",
                    ),
                    InfoSheetRobot(dialog).rows(),
                )
            }
        }
    }

    @Test
    fun talkBackStopsOnceAtEachRowAndTheReferencesHaveAHeading() {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val note = sampleNote()
                val dialog = InfoBottomSheetDialog()
                dialog.show(activity.supportFragmentManager, note)
                ScreenshotHarness.settle()
                val date = calendarAt(2024, Calendar.MARCH, 1, 10, 0)
                val reference = NoteReference("other-note", "Linked Note", date, 1)
                val viewModel = ViewModelProvider(activity)[InfoBottomSheetViewModel::class.java]
                ReflectionHelpers.getField<androidx.lifecycle.MutableLiveData<ReferenceState>>(
                    viewModel,
                    "_referenceState",
                ).value = ReferenceState.Loaded(
                    ReflectionHelpers.getField(dialog, "referenceRequest"),
                    "info-note-1",
                    listOf(reference),
                )

                assertEquals(
                    listOf(
                        listOf(
                            activity.getString(R.string.modified),
                            DateTimeUtils.getDateTextString(activity, note.modificationDate),
                        ),
                        listOf(
                            activity.getString(R.string.created),
                            DateTimeUtils.getDateTextString(activity, note.creationDate),
                        ),
                        listOf(activity.getString(R.string.words), "2"),
                        listOf(activity.getString(R.string.characters), "11"),
                        listOf(activity.getString(R.string.references)),
                        listOf("Linked Note", subtitle(activity, reference)),
                    ),
                    InfoSheetRobot(dialog).stops(),
                )
                assertTrue(InfoSheetRobot(dialog).hasReferences())
            }
        }
    }

    private fun subtitle(activity: Context, reference: NoteReference): String =
        activity.resources.getQuantityString(
            R.plurals.references_count,
            reference.count,
            reference.count,
            DateTimeUtils.getDateTextNumeric(reference.date),
        )

    private fun sampleNote(): Note = Note("info-note-1").apply {
        content = "Hello world"
        creationDate = calendarAt(2024, Calendar.JANUARY, 15, 9, 30)
        modificationDate = calendarAt(2024, Calendar.FEBRUARY, 2, 18, 45)
    }

    private fun calendarAt(year: Int, month: Int, day: Int, hour: Int, minute: Int): Calendar =
        Calendar.getInstance(TimeZone.getTimeZone("GMT")).apply {
            clear()
            set(year, month, day, hour, minute, 0)
        }
}
