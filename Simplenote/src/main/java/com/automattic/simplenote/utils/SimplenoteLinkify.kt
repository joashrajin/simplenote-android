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

    private const val PART_LENGTH = 500
    private const val PART_LONG = 4_000
    private const val PART_MAX = 8_000

    // More than an address can have: Android stops after 14 words of at most 25 characters.
    private const val ADDRESS_MAX = 500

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
        val matches = ArrayList<LinkMatch>()
        for (kind in listOf(Linkify.WEB_URLS, Linkify.EMAIL_ADDRESSES)) {
            if (mask and kind != 0) {
                matches.addAll(linksOfKind(text, kind))
            }
        }
        if (mask and Linkify.PHONE_NUMBERS != 0) {
            matches.addAll(phoneLinks(text))
        }
        if (mask and Linkify.MAP_ADDRESSES != 0) {
            try {
                matches.addAll(addressLinks(text))
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.w("SimplenoteLinkify", "Addresses are not linked", e)
            }
        }
        pruneOverlaps(matches)

        val noteLinks = SpannableString(text)
        Linkify.addLinks(noteLinks, SIMPLENOTE_LINK_PATTERN, SIMPLENOTE_SCHEME)
        matches.addAll(linksIn(noteLinks))
        matches.sortWith(compareBy<LinkMatch>({ it.start }, { it.end }, { it.url }))
        return matches
    }

    private fun linksOfKind(text: String, kind: Int, offset: Int = 0): List<LinkMatch> {
        val spannable = SpannableString(text)
        Linkify.addLinks(spannable, kind)
        return linksIn(spannable, offset)
    }

    private fun linksIn(spannable: Spannable, offset: Int = 0): ArrayList<LinkMatch> {
        val spans = spannable.getSpans(0, spannable.length, URLSpan::class.java)
        val matches = ArrayList<LinkMatch>(spans.size)
        for (span in spans) {
            val start = spannable.getSpanStart(span)
            val end = spannable.getSpanEnd(span)
            val url = span.url ?: continue
            if (start >= 0 && end > start) {
                matches.add(LinkMatch(offset + start, offset + end, url))
            }
        }
        return matches
    }

    /**
     * Android copies all the text it is given for every number that could start a phone number or an address. For a
     * long note with many numbers that takes minutes, and can use up the memory of an older device, which ends the app.
     * In parts, it copies only the part.
     */
    private fun phoneLinks(text: String): List<LinkMatch> {
        val matches = ArrayList<LinkMatch>()
        var start = 0
        while (start < text.length) {
            val end = partEnd(text, start)
            val part = text.substring(start, end)
            if (part.any(Char::isDigit)) {
                matches.addAll(linksOfKind(part, Linkify.PHONE_NUMBERS, start))
            }
            start = end
        }
        return matches
    }

    /**
     * An address can go on after the end of a part, so each part is read with what follows it. It is also read with the
     * part before, back to the last address: which of several numbers Android takes for the start of an address depends
     * on what it has read since then.
     */
    private fun addressLinks(text: String): List<LinkMatch> {
        val matches = ArrayList<LinkMatch>()
        var readFrom = 0
        var start = 0
        while (start < text.length) {
            val end = partEnd(text, start)
            val read = text.substring(readFrom, minOf(end + ADDRESS_MAX, text.length))
            val found = linksOfKind(read, Linkify.MAP_ADDRESSES, readFrom).filter { it.start < end }
            matches.addAll(found)
            val lastAddressEnd = found.maxOfOrNull { it.end } ?: 0
            readFrom = maxOf(start, lastAddressEnd)
            start = maxOf(end, lastAddressEnd)
        }
        return matches
    }

    /** Ends a part where no phone number can go on: after a line, or between two words that both are letters there. */
    internal fun partEnd(text: String, start: Int): Int {
        for (end in start + PART_LENGTH until text.length) {
            val last = text[end - 1]
            val length = end - start
            if (last == '\n' ||
                last == ' ' && text[end - 2].isLetter() && text[end].isLetter() ||
                length >= PART_LONG && last.isWhitespace() ||
                length >= PART_MAX && !last.isHighSurrogate()
            ) {
                return end
            }
        }
        return text.length
    }

    /** As [Linkify] does for the kinds of links it finds in one go: of two that overlap, the longer one stays. */
    private fun pruneOverlaps(matches: ArrayList<LinkMatch>) {
        matches.sortWith(compareBy<LinkMatch> { it.start }.thenByDescending { it.end })
        var i = 0
        while (i < matches.size - 1) {
            val first = matches[i]
            val second = matches[i + 1]
            val firstLength = first.end - first.start
            val secondLength = second.end - second.start
            when {
                first.end <= second.start -> i++
                second.end <= first.end || firstLength > secondLength -> matches.removeAt(i + 1)
                firstLength < secondLength -> matches.removeAt(i)
                else -> i++
            }
        }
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
            val streams = NoteEditorStreams.from(activity)
            val read = streams.loadNote(id) { note -> openLoadedNote(activity, note, keepsNoteList) }
            (activity as? NotesActivity)?.replaceLinkedNoteRead(read)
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
        // Read, so there is no more to keep it for.
        (activity as? NotesActivity)?.replaceLinkedNoteRead(null)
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
