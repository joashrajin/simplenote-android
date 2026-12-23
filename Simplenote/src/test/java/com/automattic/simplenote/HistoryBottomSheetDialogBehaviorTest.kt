package com.automattic.simplenote

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.DateTimeUtils
import java.util.Calendar
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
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
    private val actions = mutableListOf<String>()
    private val updatedContents = mutableListOf<String>()

    @Before
    fun setUp() {
        defaultTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("GMT"))
        controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        activity = controller.setup().get()
        host = Fragment()
        activity.supportFragmentManager.beginTransaction().add(host, "history-host").commitNow()
        registerListeners(activity, host)
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(defaultTimeZone)
    }

    @Test
    fun seekBarUpdatesNoteContentAndRestoreEnabledState() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val sheet = HistoryBottomSheetDialog()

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
        assertTrue(updatedContents.contains("Older body"))
        assertTrue(restoreButton.isEnabled)
        assertEquals(DateTimeUtils.getDateTextString(activity, olderRevision.modificationDate), dateView.text.toString())

        seekBar.progress = 1
        assertTrue(updatedContents.contains("Current body"))
        assertFalse(restoreButton.isEnabled)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun noteUpdatedWhileShowingAnOlderRevisionBecomesTheNewestPositionOnly() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3)
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, currentNote)
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        val dialog = sheet.requireDialog()
        val seekBar = dialog.findViewById<SeekBar>(R.id.seek_bar)
        val dateView = dialog.findViewById<TextView>(R.id.history_date)
        seekBar.progress = 0
        updatedContents.clear()

        sheet.onNoteUpdated(syncedNote)

        assertFalse(updatedContents.contains("Synced body"))
        val olderDate = DateTimeUtils.getDateTextString(activity, olderRevision.modificationDate)
        assertEquals(olderDate, dateView.text.toString())

        seekBar.progress = 1
        assertEquals(listOf("Synced body"), updatedContents)
        assertEquals(DateTimeUtils.getDateTextString(activity, syncedNote.modificationDate), dateView.text.toString())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun noteUpdatedWhileShowingTheNewestPositionShowsTheUpdate() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3)
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, currentNote)
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        updatedContents.clear()

        sheet.onNoteUpdated(syncedNote)

        assertEquals(listOf("Synced body"), updatedContents)
        val dateView = sheet.requireDialog().findViewById<TextView>(R.id.history_date)
        assertEquals(DateTimeUtils.getDateTextString(activity, syncedNote.modificationDate), dateView.text.toString())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun noteUpdatedWhileTheHostIsStoppedReachesTheEditorAndTheNewestPosition() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val syncedNote = note("rev-current", "Synced body", 2024, Calendar.MARCH, 3)
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, currentNote)
        controller.pause().stop()
        assertFalse(sheet.requireDialog().isShowing)

        // Before the revisions load, the editor receives the newest copy once the host starts again.
        sheet.onNoteUpdated(syncedNote)

        controller.restart().resume()
        assertEquals(listOf("Synced body"), updatedContents)
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        val seekBar = sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar)
        seekBar.progress = 0
        updatedContents.clear()
        seekBar.progress = 1
        assertEquals(listOf("Synced body"), updatedContents)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun cancelRestoreAndDismissNotifyListener() {
        val currentNote = note("rev-current", "Body", 2024, Calendar.FEBRUARY, 2)
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, currentNote)
        actions.clear()

        val dialog = sheet.requireDialog()
        dialog.findViewById<View>(R.id.cancel_history_button).performClick()
        assertTrue(sheet.didTapOnButton())
        assertEquals(listOf(HistoryBottomSheetDialog.ACTION_CANCEL), actions)

        sheet.requireDialog().dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(HistoryBottomSheetDialog.ACTION_CANCEL, HistoryBottomSheetDialog.ACTION_DISMISSED), actions)

        actions.clear()
        val secondSheet = HistoryBottomSheetDialog()
        secondSheet.show(activity.supportFragmentManager, currentNote)
        assertFalse(secondSheet.didTapOnButton())

        secondSheet.requireDialog().findViewById<View>(R.id.restore_history_button).performClick()
        assertTrue(secondSheet.didTapOnButton())
        assertTrue(actions.contains(HistoryBottomSheetDialog.ACTION_RESTORE))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun survivesActivityRecreationPreservingSliderPositionAndDeliveringActions() {
        val currentNote = note("rev-current", "Current body", 2024, Calendar.FEBRUARY, 2)
        val olderRevision = note("rev-old", "Older body", 2024, Calendar.JANUARY, 15)
        val original = HistoryBottomSheetDialog()
        original.show(activity.supportFragmentManager, currentNote)
        original.onRevisionsResult(original.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderRevision)))
        original.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress = 0
        actions.clear()
        updatedContents.clear()

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        val recreatedActivity = controller.get()
        val recreatedHost = recreatedActivity.supportFragmentManager.findFragmentByTag("history-host")!!
        registerListeners(recreatedActivity, recreatedHost)
        val recreatedSheet = recreatedActivity.supportFragmentManager.findFragmentByTag(HistoryBottomSheetDialog.TAG)
            as? HistoryBottomSheetDialog
        assertNotNull(recreatedSheet)
        assertNotSame(original, recreatedSheet)
        assertTrue(recreatedSheet!!.isHistoryLoaded)
        val recreatedDialog = recreatedSheet.requireDialog()
        assertEquals(0, recreatedDialog.findViewById<SeekBar>(R.id.seek_bar).progress)
        assertTrue(recreatedDialog.findViewById<View>(R.id.restore_history_button).isEnabled)

        recreatedDialog.findViewById<View>(R.id.restore_history_button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(HistoryBottomSheetDialog.ACTION_RESTORE), actions)
    }

    private fun registerListeners(targetActivity: FragmentActivity, owner: Fragment) {
        targetActivity.supportFragmentManager.setFragmentResultListener(
            HistoryBottomSheetDialog.REQUEST_KEY_ACTION,
            owner,
        ) { _, bundle ->
            bundle.getString(HistoryBottomSheetDialog.RESULT_ACTION)?.let(actions::add)
        }
        targetActivity.supportFragmentManager.setFragmentResultListener(
            HistoryBottomSheetDialog.REQUEST_KEY_UPDATE_NOTE,
            owner,
        ) { _, bundle ->
            bundle.getString(HistoryBottomSheetDialog.RESULT_CONTENT)?.let(updatedContents::add)
        }
    }

    private fun note(key: String, body: String, year: Int, month: Int, day: Int): Note = Note(key).apply {
        content = body
        modificationDate = Calendar.getInstance(TimeZone.getTimeZone("GMT")).apply {
            clear()
            set(year, month, day, 12, 0, 0)
        }
    }
}
