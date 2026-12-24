package com.automattic.simplenote.utils

import android.app.Activity
import android.content.Intent
import android.text.Editable
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.URLSpan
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
import com.automattic.simplenote.models.nullIfTooLong
import com.simperium.client.BucketObjectMissingException
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import java.util.regex.Pattern

object SimplenoteLinkify {
    data class LinkMatch(val start: Int, val end: Int, val url: String)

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
    @Suppress("DEPRECATION")
    fun computeLinks(snapshot: CharSequence, mask: Int): List<LinkMatch> {
        if (mask == 0 || snapshot.isEmpty()) {
            return emptyList()
        }

        val text = snapshot.toString()
        var spannable = SpannableString(text)
        try {
            Linkify.addLinks(spannable, mask)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            val fallbackMask = mask and Linkify.MAP_ADDRESSES.inv()
            if (fallbackMask == mask) {
                throw e
            }
            spannable = SpannableString(text)
            if (fallbackMask != 0) {
                Linkify.addLinks(spannable, fallbackMask)
            }
        }
        Linkify.addLinks(spannable, SIMPLENOTE_LINK_PATTERN, SIMPLENOTE_SCHEME)

        val spans = spannable.getSpans(0, spannable.length, URLSpan::class.java)
        if (spans.isEmpty()) {
            return emptyList()
        }

        val matches = ArrayList<LinkMatch>(spans.size)
        for (span in spans) {
            val start = spannable.getSpanStart(span)
            val end = spannable.getSpanEnd(span)
            val url = span.url ?: continue
            if (start >= 0 && end > start) {
                matches.add(LinkMatch(start, end, url))
            }
        }
        matches.sortWith(compareBy<LinkMatch>({ it.start }, { it.end }, { it.url }))
        return matches
    }

    @JvmStatic
    fun applyLinkDiff(editable: Editable, matches: List<LinkMatch>): Boolean {
        val existingSpans = editable.getSpans(0, editable.length, URLSpan::class.java)
        if (existingSpans.isEmpty() && matches.isEmpty()) {
            return false
        }

        val desired = HashSet<LinkMatch>(matches.size)
        for (match in matches) {
            desired.add(match)
        }

        val kept = HashSet<LinkMatch>(matches.size)
        var changed = false

        for (span in existingSpans) {
            val start = editable.getSpanStart(span)
            val end = editable.getSpanEnd(span)
            val url = span.url
            val current = if (url != null && start >= 0 && end > start) {
                LinkMatch(start, end, url)
            } else {
                null
            }
            if (current != null && current in desired && kept.add(current)) {
                continue
            }
            editable.removeSpan(span)
            changed = true
        }

        val length = editable.length
        for (match in matches) {
            if (match !in kept && match.start >= 0 && match.end <= length && match.start < match.end) {
                editable.setSpan(
                    URLSpan(match.url),
                    match.start,
                    match.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                kept.add(match)
                changed = true
            }
        }

        return changed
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
            openLoadedNote(activity, nullIfTooLong { bucket.get(id) }, keepsNoteList)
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
                if (activity.isAskingForPasscode) {
                    return
                }
                val intent = Intent(activity, NoteEditorActivity::class.java).apply {
                    putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, false)
                    putExtra(NoteEditorFragment.ARG_ITEM_ID, note.simperiumKey)
                    putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, note.isMarkdownEnabled)
                    putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, note.isPreviewEnabled)
                }
                val isSameNote = note.simperiumKey != null && note.simperiumKey == activity.currentNoteId
                activity.startActivity(intent)
                activity.askForPasscodeIfResumedWithoutIt()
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
