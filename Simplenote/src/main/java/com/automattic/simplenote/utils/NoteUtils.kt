package com.automattic.simplenote.utils

import android.app.Activity
import android.content.Intent
import androidx.core.util.Consumer
import com.automattic.simplenote.NoteEditorActivity
import com.automattic.simplenote.NoteEditorStreams
import com.automattic.simplenote.NotesActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.NumberFormat

object NoteUtils {
    @JvmStatic
    fun setNotePin(note: Note?, isPinned: Boolean, activity: Activity, onComplete: Consumer<Note?>) {
        if (note != null && isPinned != note.isPinned) {
            NoteEditorStreams.from(activity).setPinned(note.simperiumKey, isPinned, onComplete)

            AnalyticsTracker.track(
                if (isPinned) AnalyticsTracker.Stat.EDITOR_NOTE_PINNED else AnalyticsTracker.Stat.EDITOR_NOTE_UNPINNED,
                AnalyticsTracker.CATEGORY_NOTE,
                "pin_button"
            )
        }
    }

    @JvmStatic
    fun deleteNote(note: Note?, activity: Activity?, isDeleted: Boolean = note?.isDeleted != true) {
        if (note != null) {
            NoteEditorStreams.from(activity!!).setTrashed(note.simperiumKey, isDeleted)
            val resultIntent = Intent()
            if (isDeleted) {
                resultIntent.putExtra(Simplenote.DELETED_NOTE_ID, note.simperiumKey)
            }
            activity.setResult(Activity.RESULT_OK, resultIntent)

            AnalyticsTracker.track(
                AnalyticsTracker.Stat.EDITOR_NOTE_DELETED,
                AnalyticsTracker.CATEGORY_NOTE,
                "trash_menu_item"
            )
        }
    }

    @JvmStatic
    fun getCharactersCount(content: String): String {
        return NumberFormat.getInstance().format(content.length.toLong())
    }

    @JvmStatic
    fun getWordCount(content: String): String {
        var words = 0
        var inWord = false
        for (i in content.indices) {
            if (isAsciiWordChar(content[i])) {
                if (!inWord) {
                    words++
                    inWord = true
                }
            } else {
                inWord = false
            }
        }
        return NumberFormat.getInstance().format(words.toLong())
    }

    private fun isAsciiWordChar(c: Char): Boolean {
        return c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
    }

    @JvmStatic
    fun showDialogDeletePermanently(activity: Activity, note: Note?) {
        MaterialAlertDialogBuilder(activity, R.style.ThemeOverlay_Simplestyle_Dialog_Destructive)
            .setTitle(R.string.delete_dialog_title)
            .setMessage(R.string.delete_dialog_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(
                R.string.delete
            ) { _, _ ->
                if (note != null) {
                    // Clear the list's selection before the delete's own refreshes, which would otherwise take it
                    // for a delete on another device.
                    val noteToOpen = (activity as? NotesActivity)?.beginLocalPermanentDelete(note.simperiumKey)
                    NoteEditorStreams.from(activity).permanentlyDelete(
                        note.simperiumKey,
                        // Restored elsewhere: the note stays on screen.
                        onKept = { (activity as? NotesActivity)?.keepRestoredNote(it) },
                    ) {
                        // Open the next note, or the placeholder, for large devices in landscape.
                        if (activity is NotesActivity) {
                            activity.finishLocalPermanentDelete(noteToOpen)
                        // Close editor for small devices and large devices in portrait.
                        } else if (activity is NoteEditorActivity) {
                            activity.close()
                        }
                    }
                } else {
                    DialogUtils.showDialogWithEmail(
                        activity,
                        activity.getString(R.string.delete_dialog_error_message)
                    )
                }
            }
            .show()
    }
}
