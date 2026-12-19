package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.DialogInterface
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NoteEditorStreams
import com.automattic.simplenote.NotesRepositoryEntryPoint
import com.automattic.simplenote.R
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyBlocking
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
        val repository = mock<NotesRepository> {
            onBlocking { setPinned(any(), any()) } doReturn emptyList<Note>()
        }
        var completions = 0
        mockEntryPointAccessors(repository).use {
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.setNotePin(note, true, activity) { completions++ }
                shadowOf(Looper.getMainLooper()).idle()

                verifyBlocking(repository) { setPinned(listOf("note-key"), true) }
                assertEquals(1, completions)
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
        val repository = mock<NotesRepository> {
            onBlocking { setPinned(any(), any()) } doReturn emptyList<Note>()
        }
        var completions = 0
        mockEntryPointAccessors(repository).use {
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.setNotePin(note, false, activity) { completions++ }
                shadowOf(Looper.getMainLooper()).idle()

                verifyBlocking(repository) { setPinned(listOf("note-key"), false) }
                assertEquals(1, completions)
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
        val repository = mock<NotesRepository>()
        mockEntryPointAccessors(repository).use {
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.deleteNote(note, activity)
                shadowOf(Looper.getMainLooper()).idle()

                verifyBlocking(repository) { setTrashed(listOf("note-key"), true) }
                assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
                assertEquals("note-key", shadowOf(activity).resultIntent?.getStringExtra(Simplenote.DELETED_NOTE_ID))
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
        val repository = mock<NotesRepository>()
        mockEntryPointAccessors(repository).use {
            Mockito.mockStatic(AnalyticsTracker::class.java).use { analyticsStatic ->
                NoteUtils.deleteNote(note, activity)
                shadowOf(Looper.getMainLooper()).idle()

                verifyBlocking(repository) { setTrashed(listOf("note-key"), false) }
                assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
                assertNull(shadowOf(activity).resultIntent?.getStringExtra(Simplenote.DELETED_NOTE_ID))
            }
        }
    }

    @Test
    fun showDialogDeletePermanentlyShowsDeleteDialogAndDeletesOnConfirm() {
        val note = mock<Note>()
        whenever(note.simperiumKey).thenReturn("note-key")
        val repository = mock<NotesRepository>()
        mockEntryPointAccessors(repository).use {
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

            verifyBlocking(repository) { permanentlyDelete("note-key") }
        }
    }

    @Test
    fun showDialogDeletePermanentlyShowsNoteTitleAndDestructiveButtonColor() {
        val note = mock<Note>()
        whenever(note.simperiumKey).thenReturn("note-key")
        whenever(note.title).thenReturn("Meeting Notes")

        NoteUtils.showDialogDeletePermanently(activity, note)
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(
            activity.getString(R.string.delete_dialog_message_with_title, "Meeting Notes"),
            dialog.findViewById<TextView>(android.R.id.message)?.text?.toString()
        )
        assertEquals(
            activity.getColor(R.color.text_button_red),
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).currentTextColor
        )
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

    private fun mockEntryPointAccessors(repository: NotesRepository): MockedStatic<EntryPointAccessors> {
        val entryPoint = mock<NotesRepositoryEntryPoint>()
        whenever(entryPoint.notesRepository()).thenReturn(repository)
        return Mockito.mockStatic(EntryPointAccessors::class.java).also { entryPointAccessors ->
            entryPointAccessors.`when`<NotesRepositoryEntryPoint> {
                EntryPointAccessors.fromApplication(any(), eq(NotesRepositoryEntryPoint::class.java))
            }.thenReturn(entryPoint)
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
