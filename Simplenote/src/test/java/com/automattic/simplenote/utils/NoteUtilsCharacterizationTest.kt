package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NoteEditorStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.text.NumberFormat

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteUtilsCharacterizationTest {
    private lateinit var activity: AppCompatActivity

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(ThemeUtils.getStyle(app))
        activity = controller.setup().get()
    }

    @Test
    fun charactersCountFormatsLengthWithDefaultNumberFormat() {
        assertEquals(NumberFormat.getInstance().format(0), NoteUtils.getCharactersCount(""))
        assertEquals(NumberFormat.getInstance().format(5), NoteUtils.getCharactersCount("hello"))
        assertEquals(NumberFormat.getInstance().format(12345), NoteUtils.getCharactersCount("a".repeat(12345)))
    }

    @Test
    fun wordCountCountsWordsSeparatedByUnicodeWhitespace() {
        assertEquals(NumberFormat.getInstance().format(1), NoteUtils.getWordCount("\u2003hello\u2003"))
        assertEquals(NumberFormat.getInstance().format(2), NoteUtils.getWordCount("a\u2003b"))
    }

    @Test
    fun setNotePinIgnoresNullNote() {
        Mockito.mockStatic(NoteEditorStreams::class.java).use { streamsStatic ->
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.setNotePin(null, true, activity) { }
                streamsStatic.verifyNoInteractions()
                analyticsStatic.verifyNoInteractions()
            }
        }
    }

    @Test
    fun setNotePinIgnoresUnchangedPinState() {
        val note = pinStateNote(pinned = true)
        Mockito.mockStatic(NoteEditorStreams::class.java).use { streamsStatic ->
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.setNotePin(note, true, activity) { }
                streamsStatic.verifyNoInteractions()
                analyticsStatic.verifyNoInteractions()
            }
        }
    }

    @Test
    fun setNotePinStreamsAndTracksPinnedWhenPinning() {
        val note = pinStateNote(pinned = false)
        val streams = mock<NoteEditorStreams>()
        mockNoteEditorStreams(streams).use {
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.setNotePin(note, true, activity) { }

                verify(streams).setPinned(eq("note-key"), eq(true), any())
                analyticsStatic.verify {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.EDITOR_NOTE_PINNED,
                        AnalyticsTracker.CATEGORY_NOTE,
                        "pin_button"
                    )
                }
            }
        }
    }

    @Test
    fun setNotePinStreamsAndTracksUnpinnedWhenUnpinning() {
        val note = pinStateNote(pinned = true)
        val streams = mock<NoteEditorStreams>()
        mockNoteEditorStreams(streams).use {
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.setNotePin(note, false, activity) { }

                verify(streams).setPinned(eq("note-key"), eq(false), any())
                analyticsStatic.verify {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.EDITOR_NOTE_UNPINNED,
                        AnalyticsTracker.CATEGORY_NOTE,
                        "pin_button"
                    )
                }
            }
        }
    }

    @Test
    fun deleteNoteIgnoresNullNote() {
        val activityMock = mock<Activity>()
        Mockito.mockStatic(NoteEditorStreams::class.java).use { streamsStatic ->
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.deleteNote(null, activityMock)
                streamsStatic.verifyNoInteractions()
                analyticsStatic.verifyNoInteractions()
                Mockito.verifyNoInteractions(activityMock)
            }
        }
    }

    @Test
    fun deleteNoteTrashesActiveNoteAndReportsDeletedId() {
        val note = deletedStateNote(deleted = false)
        val streams = mock<NoteEditorStreams>()
        val activityMock = mock<Activity>()
        val resultIntent = argumentCaptor<Intent>()
        mockNoteEditorStreams(streams).use {
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.deleteNote(note, activityMock)

                verify(streams).setTrashed("note-key", true)
                verify(activityMock).setResult(eq(Activity.RESULT_OK), resultIntent.capture())
                assertEquals("note-key", resultIntent.firstValue.getStringExtra(Simplenote.DELETED_NOTE_ID))
                analyticsStatic.verify {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.EDITOR_NOTE_DELETED,
                        AnalyticsTracker.CATEGORY_NOTE,
                        "trash_menu_item"
                    )
                }
            }
        }
    }

    @Test
    fun deleteNoteUntrashesDeletedNoteWithoutDeletedIdExtra() {
        val note = deletedStateNote(deleted = true)
        val streams = mock<NoteEditorStreams>()
        val activityMock = mock<Activity>()
        val resultIntent = argumentCaptor<Intent>()
        mockNoteEditorStreams(streams).use {
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.deleteNote(note, activityMock)

                verify(streams).setTrashed("note-key", false)
                verify(activityMock).setResult(eq(Activity.RESULT_OK), resultIntent.capture())
                assertNull(resultIntent.firstValue.getStringExtra(Simplenote.DELETED_NOTE_ID))
            }
        }
    }

    @Test
    fun showDialogDeletePermanentlyShowsDeleteDialogAndDeletesOnConfirm() {
        val note = mock<Note>()
        whenever(note.simperiumKey).thenReturn("note-key")
        val streams = mock<NoteEditorStreams>()
        mockNoteEditorStreams(streams).use {
            NoteUtils.showDialogDeletePermanently(activity, note)
            shadowOf(Looper.getMainLooper()).idle()

            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            assertEquals(
                activity.getString(R.string.delete_dialog_title),
                dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.text?.toString()
            )
            assertEquals(
                activity.getString(R.string.delete_dialog_message),
                dialog.findViewById<TextView>(android.R.id.message)?.text?.toString()
            )

            dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            verify(streams).permanentlyDelete(eq("note-key"), any())
        }
    }

    @Test
    fun showDialogDeletePermanentlyWithNullNoteShowsErrorOnConfirm() {
        Mockito.mockStatic(DialogUtils::class.java).use { dialogUtilsStatic ->
            NoteUtils.showDialogDeletePermanently(activity, null)
            shadowOf(Looper.getMainLooper()).idle()

            val dialog = ShadowDialog.getLatestDialog() as AlertDialog

            dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            dialogUtilsStatic.verify {
                DialogUtils.showDialogWithEmail(activity, activity.getString(R.string.delete_dialog_error_message))
            }
        }
    }

    private fun mockNoteEditorStreams(streams: NoteEditorStreams): MockedStatic<NoteEditorStreams> {
        return Mockito.mockStatic(NoteEditorStreams::class.java) { invocation ->
            if (invocation.method.name == "from") streams else null
        }
    }

    private fun pinStateNote(pinned: Boolean): Note {
        val note = mock<Note>()
        whenever(note.simperiumKey).thenReturn("note-key")
        whenever(note.isPinned).thenReturn(pinned)
        return note
    }

    private fun deletedStateNote(deleted: Boolean): Note {
        val note = mock<Note>()
        whenever(note.simperiumKey).thenReturn("note-key")
        whenever(note.isDeleted).thenReturn(deleted)
        return note
    }
}