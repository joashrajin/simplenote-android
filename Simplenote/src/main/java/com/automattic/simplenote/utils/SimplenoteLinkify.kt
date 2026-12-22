package com.automattic.simplenote.utils

import android.app.Activity
import android.content.Intent
import android.text.Spannable
import android.text.SpannableString
import android.text.util.Linkify
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import com.automattic.simplenote.NoteEditorActivity
import com.automattic.simplenote.NoteEditorFragment
import com.automattic.simplenote.NoteEditorStreams
import com.automattic.simplenote.NotesActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.simperium.client.BucketObjectMissingException
import dagger.hilt.android.EntryPointAccessors
import java.util.regex.Pattern

object SimplenoteLinkify {
    const val SIMPLENOTE_SCHEME = "simplenote://"
    const val SIMPLENOTE_LINK_PREFIX = "${SIMPLENOTE_SCHEME}note/"
    const val SIMPLENOTE_LINK_ID = "([a-zA-Z0-9_\\.\\-%@]{1,256})"

    @JvmField
    val SIMPLENOTE_LINK_PATTERN: Pattern = Pattern.compile(SIMPLENOTE_LINK_PREFIX + SIMPLENOTE_LINK_ID)

    // Works the same as Linkify.addLinks, but doesn't set movement method
    @JvmStatic
    fun addLinks(text: TextView, mask: Int): Boolean {
        if (mask == 0) {
            return false
        }

        val content = text.text
        if (content is Spannable) {
            val linked = Linkify.addLinks(content, mask)
            Linkify.addLinks(content, SIMPLENOTE_LINK_PATTERN, SIMPLENOTE_SCHEME)
            return linked
        } else {
            val spannable = SpannableString.valueOf(content)
            val linked = Linkify.addLinks(spannable, mask)
            val noteLinked = Linkify.addLinks(spannable, SIMPLENOTE_LINK_PATTERN, SIMPLENOTE_SCHEME)
            if (linked || noteLinked) {
                text.text = spannable
                return true
            }
            return false
        }
    }

    @JvmStatic
    fun getNoteLink(id: String?): String = "($SIMPLENOTE_LINK_PREFIX$id)"

    @JvmStatic
    fun getNoteLinkWithTitle(title: String?, id: String?): String {
        val escapedTitle = title.toString()
            .replace("\\", "\\\\")
            .replace("[", "\\[")
            .replace("]", "\\]")
        return "[$escapedTitle]${getNoteLink(id)}"
    }

    /** With [keepsNoteList], a note list keeps the tag it shows, as long as that list can have the note. */
    @JvmStatic
    @JvmOverloads
    fun openNote(activity: Activity, id: String, keepsNoteList: Boolean = false) {
        if (activity is LifecycleOwner) {
            NoteEditorStreams.from(activity).loadNote(id) { note -> openLoadedNote(activity, note, keepsNoteList) }
            return
        }

        val bucket = EntryPointAccessors.fromApplication(
            activity.applicationContext,
            AppEntryPoint::class.java
        ).notesBucket()

        try {
            openLoadedNote(activity, bucket.get(id), keepsNoteList)
        } catch (_: BucketObjectMissingException) {
            openLoadedNote(activity, null, keepsNoteList)
        }
    }

    private fun openLoadedNote(activity: Activity, note: Note?, keepsNoteList: Boolean) {
        if (note == null) {
            Toast.makeText(activity, R.string.open_note_error, Toast.LENGTH_SHORT).show()
            Log.d("openNote", activity.getString(R.string.open_note_error))
            return
        }

        when (activity) {
            is NotesActivity -> {
                if (!keepsNoteList || note.isDeleted != activity.isTrashSelected()) {
                    if (note.isDeleted) {
                        activity.selectTrashTag()
                    } else {
                        activity.selectDefaultTag()
                    }
                }
                activity.onNoteSelected(
                    note.simperiumKey,
                    null,
                    note.isMarkdownEnabled,
                    note.isPreviewEnabled
                )
                activity.scrollToSelectedNote(note.simperiumKey)
            }
            is NoteEditorActivity -> {
                val intent = Intent(activity, NoteEditorActivity::class.java).apply {
                    putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, false)
                    putExtra(NoteEditorFragment.ARG_ITEM_ID, note.simperiumKey)
                    putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, note.isMarkdownEnabled)
                    putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, note.isPreviewEnabled)
                }
                val isSameNote = note.simperiumKey != null && note.simperiumKey == activity.currentNoteId
                activity.startActivity(intent)
                if (isSameNote) {
                    activity.finish()
                }
            }
            else -> {
                Toast.makeText(activity, R.string.open_note_error, Toast.LENGTH_SHORT).show()
                Log.d("openNote", "Activity is not NotesActivity nor NoteEditorActivity")
            }
        }
    }
}
