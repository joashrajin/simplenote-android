package com.automattic.simplenote

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.automattic.simplenote.HistoryBottomSheetDialog.HistorySheetListener
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.NetworkChecker
import com.automattic.simplenote.viewmodels.HistoryBottomSheetViewModel
import java.time.Duration
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HistoryBottomSheetDialogBehaviorTest {
    private lateinit var defaultTimeZone: TimeZone
    private lateinit var controller: ActivityController<FragmentActivity>
    private lateinit var activity: FragmentActivity
    private lateinit var host: Fragment
    private lateinit var listener: HistorySheetListener
    private lateinit var notesRepository: NotesRepository
    private var isOnline: Boolean = true
    private lateinit var viewModel: HistoryBottomSheetViewModel

    @Before
    fun setUp() {
        defaultTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("GMT"))
        ShadowToast.reset()
        controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        activity = controller.setup().get()
        host = Fragment()
        activity.supportFragmentManager.beginTransaction().add(host, "history-host").commitNow()
        listener = mock()
        notesRepository = mock()
        isOnline = true
        viewModel = HistoryBottomSheetViewModel(notesRepository, NetworkChecker { isOnline })
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(defaultTimeZone)
    }

    @Test
    fun seekBarUpdatesNoteContentAndRestoreEnabledState() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2, version = 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15, version = 1)
        val gate = CompletableDeferred<RevisionsResult>()
        notesRepository.stub {
            onBlocking { getRevisions("rev-current", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doSuspendableAnswer { gate.await() }
        }
        val sheet = createSheet()

        sheet.show(activity.supportFragmentManager, currentNote)
        assertFalse(sheet.isHistoryLoaded)
        assertFalse(sheet.didTapOnButton())

        val gen = sheet.beginRevisionsRequest()
        sheet.onRevisionsResult(gen, RevisionsResult.Success(listOf(olderRevision)))

        assertTrue(sheet.isHistoryLoaded)
        val dialog = sheet.requireDialog()
        val seekBar = dialog.findViewById<SeekBar>(R.id.seek_bar)
        val restoreButton = dialog.findViewById<View>(R.id.restore_history_button)
        val dateView = dialog.findViewById<TextView>(R.id.history_date)

        assertEquals(1, seekBar.max)
        assertEquals(1, seekBar.progress)

        seekBar.progress = 0
        verify(listener, atLeastOnce()).onHistoryUpdateNote("Older body")
        assertTrue(restoreButton.isEnabled)
        assertEquals(DateTimeUtils.getDateTextString(activity, olderRevision.modificationDate), dateView.text.toString())

        seekBar.progress = 1
        verify(listener, atLeastOnce()).onHistoryUpdateNote("Current body")
        assertFalse(restoreButton.isEnabled)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun noteUpdatedWhileShowingAnOlderRevisionBecomesTheNewestPositionOnly() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2, version = 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15, version = 1)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3, version = 3)
        val sheet = createSheet()
        sheet.show(activity.supportFragmentManager, currentNote)
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        val dialog = sheet.requireDialog()
        val seekBar = dialog.findViewById<SeekBar>(R.id.seek_bar)
        val dateView = dialog.findViewById<TextView>(R.id.history_date)
        seekBar.progress = 0

        sheet.onNoteUpdated(syncedNote)

        verify(listener, never()).onHistoryUpdateNote("Synced body")
        val olderDate = DateTimeUtils.getDateTextString(activity, olderRevision.modificationDate)
        assertEquals(olderDate, dateView.text.toString())

        seekBar.progress = 1
        verify(listener).onHistoryUpdateNote("Synced body")
        assertEquals(DateTimeUtils.getDateTextString(activity, syncedNote.modificationDate), dateView.text.toString())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun noteUpdatedWhileShowingTheNewestPositionShowsTheUpdate() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2, version = 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15, version = 1)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3, version = 3)
        val sheet = createSheet()
        sheet.show(activity.supportFragmentManager, currentNote)
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))

        sheet.onNoteUpdated(syncedNote)

        verify(listener).onHistoryUpdateNote("Synced body")
        val dateView = sheet.requireDialog().findViewById<TextView>(R.id.history_date)
        assertEquals(DateTimeUtils.getDateTextString(activity, syncedNote.modificationDate), dateView.text.toString())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun noteUpdatedWhileTheHostIsStoppedReachesTheEditorAndTheNewestPosition() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2, version = 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15, version = 1)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3, version = 3)
        val gate = CompletableDeferred<RevisionsResult>()
        notesRepository.stub {
            onBlocking { getRevisions("rev-current", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doSuspendableAnswer { gate.await() }
        }
        val sheet = createSheet()
        sheet.show(activity.supportFragmentManager, currentNote)
        controller.pause().stop()
        assertFalse(sheet.requireDialog().isShowing)

        // Before the revisions load, the editor shows the newest copy.
        sheet.onNoteUpdated(syncedNote)
        verify(listener).onHistoryUpdateNote("Synced body")

        controller.restart().resume()
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        val seekBar = sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar)
        seekBar.progress = 0
        clearInvocations(listener)
        seekBar.progress = 1
        verify(listener).onHistoryUpdateNote("Synced body")
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun cancelRestoreAndDismissNotifyListener() {
        val currentNote = note("rev-current", "Body", 2024, Calendar.FEBRUARY, 2, version = 2)
        val sheet = createSheet()
        sheet.show(activity.supportFragmentManager, currentNote)

        val dialog = sheet.requireDialog()
        dialog.findViewById<View>(R.id.cancel_history_button).performClick()
        assertTrue(sheet.didTapOnButton())
        verify(listener).onHistoryCancelClicked()

        sheet.requireDialog().dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        verify(listener).onHistoryDismissed()

        val secondSheet = createSheet()
        secondSheet.show(activity.supportFragmentManager, currentNote)
        assertFalse(secondSheet.didTapOnButton())

        secondSheet.requireDialog().findViewById<View>(R.id.restore_history_button).performClick()
        assertTrue(secondSheet.didTapOnButton())
        verify(listener).onHistoryRestoreClicked()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun singleVersionNoteShowsEmptyStateWithCloseButtonAndNoToast() {
        val singleVersionNote = note("new-note", "Just created", 2024, Calendar.FEBRUARY, 2, version = 1)
        val sheet = createSheet()

        sheet.show(activity.supportFragmentManager, singleVersionNote)
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = sheet.requireDialog()
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_empty_view).visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_loading_view).visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_slider_view).visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_offline_view).visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_error_view).visibility)
        assertNull(ShadowToast.getLatestToast())

        dialog.findViewById<View>(R.id.history_empty_close_button).performClick()
        assertTrue(sheet.didTapOnButton())
        verify(listener).onHistoryCancelClicked()
    }

    @Test
    fun offlineStateShowsCloseAndRetryAndRecoversWhenOnline() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2, version = 3)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15, version = 1)
        isOnline = false
        notesRepository.stub {
            onBlocking { getRevisions("rev-current", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doReturn(RevisionsResult.Success(listOf(olderRevision)))
        }
        val sheet = createSheet()

        sheet.show(activity.supportFragmentManager, currentNote)
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = sheet.requireDialog()
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_offline_view).visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_loading_view).visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_offline_close_button).visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_offline_retry_button).visibility)

        // Regain connectivity and tap Retry.
        isOnline = true
        dialog.findViewById<View>(R.id.history_offline_retry_button).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(sheet.isHistoryLoaded)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_slider_view).visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_offline_view).visibility)
    }

    @Test
    fun errorStateStaysOpenPastTenSecondsWithoutToastAndCanRetry() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2, version = 3)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15, version = 1)
        var attempts = 0
        notesRepository.stub {
            onBlocking { getRevisions("rev-current", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doSuspendableAnswer {
                    attempts++
                    if (attempts == 1) RevisionsResult.Timeout else RevisionsResult.Success(listOf(olderRevision))
                }
        }
        val sheet = createSheet()

        sheet.show(activity.supportFragmentManager, currentNote)
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = sheet.requireDialog()
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_error_view).visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_loading_view).visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_error_close_button).visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_error_retry_button).visibility)

        // Waiting past 10 seconds must not auto-dismiss or show a toast.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(15))
        assertTrue(dialog.isShowing)
        assertNull(ShadowToast.getLatestToast())

        // Tapping Retry loads the revision slider in place.
        dialog.findViewById<View>(R.id.history_error_retry_button).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(sheet.isHistoryLoaded)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_slider_view).visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_error_view).visibility)
    }

    @Test
    fun emptyRevisionsSuccessHidesSpinnerAndShowsEmptyState() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2, version = 3)
        notesRepository.stub {
            onBlocking { getRevisions("rev-current", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doReturn(RevisionsResult.Success(emptyList()))
        }
        val sheet = createSheet()

        sheet.show(activity.supportFragmentManager, currentNote)
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = sheet.requireDialog()
        assertFalse(sheet.isHistoryLoaded)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_loading_view).visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_empty_view).visibility)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_slider_view).visibility)
    }

    private fun createSheet(): HistoryBottomSheetDialog =
        HistoryBottomSheetDialog(host, listener) { viewModel }

    private fun note(
        key: String,
        body: String,
        year: Int,
        month: Int,
        day: Int,
        version: Int = 2,
    ): Note = org.mockito.kotlin.spy(
        Note(key).apply {
            content = body
            modificationDate = Calendar.getInstance(TimeZone.getTimeZone("GMT")).apply {
                clear()
                set(year, month, day, 12, 0, 0)
            }
        }
    ).apply {
        doReturn(version).`when`(this).version
    }
}
