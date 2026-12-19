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
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.DateTimeUtils
import java.util.Calendar
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HistoryBottomSheetDialogBehaviorTest {
    private lateinit var defaultTimeZone: TimeZone
    private lateinit var controller: ActivityController<FragmentActivity>
    private lateinit var activity: FragmentActivity
    private lateinit var host: Fragment
    private lateinit var listener: HistorySheetListener

    @Before
    fun setUp() {
        defaultTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("GMT"))
        controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        activity = controller.setup().get()
        host = Fragment()
        activity.supportFragmentManager.beginTransaction().add(host, "history-host").commitNow()
        listener = mock()
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(defaultTimeZone)
    }

    @Test
    fun seekBarUpdatesNoteContentAndRestoreEnabledState() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val sheet = HistoryBottomSheetDialog(host, listener)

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
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3)
        val sheet = HistoryBottomSheetDialog(host, listener)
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
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3)
        val sheet = HistoryBottomSheetDialog(host, listener)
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
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3)
        val sheet = HistoryBottomSheetDialog(host, listener)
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
        val currentNote = note("rev-current", "Body", 2024, Calendar.FEBRUARY, 2)
        val sheet = HistoryBottomSheetDialog(host, listener)
        sheet.show(activity.supportFragmentManager, currentNote)

        val dialog = sheet.requireDialog()
        dialog.findViewById<View>(R.id.cancel_history_button).performClick()
        assertTrue(sheet.didTapOnButton())
        verify(listener).onHistoryCancelClicked()

        sheet.requireDialog().dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        verify(listener).onHistoryDismissed()

        val secondSheet = HistoryBottomSheetDialog(host, listener)
        secondSheet.show(activity.supportFragmentManager, currentNote)
        assertFalse(secondSheet.didTapOnButton())

        secondSheet.requireDialog().findViewById<View>(R.id.restore_history_button).performClick()
        assertTrue(secondSheet.didTapOnButton())
        verify(listener).onHistoryRestoreClicked()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun note(key: String, body: String, year: Int, month: Int, day: Int): Note = Note(key).apply {
        content = body
        modificationDate = Calendar.getInstance(TimeZone.getTimeZone("GMT")).apply {
            clear()
            set(year, month, day, 12, 0, 0)
        }
    }
}
