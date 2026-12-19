package com.automattic.simplenote.utils

import android.content.Context
import android.text.Editable
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import androidx.core.content.ContextCompat
import com.automattic.simplenote.R
import com.automattic.simplenote.widgets.CenteredImageSpan
import com.automattic.simplenote.widgets.CheckableSpan
import java.util.regex.Pattern

object ChecklistUtils {
    const val CHAR_BALLOT_BOX = '\u2610'
    const val CHAR_BALLOT_BOX_CHECK = '\u2611'
    const val CHAR_BULLET = '\u2022'
    const val CHAR_NO_BREAK_SPACE = '\u00a0'
    const val CHAR_VECTOR_CROSS_PRODUCT = '\u2a2f'
    const val CHECKLIST_OFFSET = 3

    const val CHECKLIST_REGEX = "(\\s+)?(-[ \\t]+\\[[xX\\s]?\\])"
    const val CHECKLIST_REGEX_LINES = "^(\\s+)?(-[ \\t]+\\[[xX\\s]?\\])"
    const val CHECKLIST_REGEX_LINES_CHECKED = "^(\\s+)?(-[ \\t]+\\[[xX]?\\])"
    const val CHECKLIST_REGEX_LINES_UNCHECKED = "^(\\s+)?(-[ \\t]+\\[[\\s]?\\])"
    const val CHECKED_MARKDOWN_PREVIEW = "- [$CHAR_VECTOR_CROSS_PRODUCT]"
    const val CHECKED_MARKDOWN = "- [x]"
    const val UNCHECKED_MARKDOWN = "- [ ]"

    private val CHECKLIST_PATTERN: Pattern = Pattern.compile(CHECKLIST_REGEX, Pattern.MULTILINE)
    private val CHECKLIST_LINES_PATTERN: Pattern = Pattern.compile(CHECKLIST_REGEX_LINES, Pattern.MULTILINE)
    private val CHECKLIST_LINES_CHECKED_PATTERN: Pattern =
        Pattern.compile(CHECKLIST_REGEX_LINES_CHECKED, Pattern.MULTILINE)
    private val CHECKLIST_LINES_UNCHECKED_PATTERN: Pattern =
        Pattern.compile(CHECKLIST_REGEX_LINES_UNCHECKED, Pattern.MULTILINE)

    private fun patternFor(regex: String): Pattern = when (regex) {
        CHECKLIST_REGEX -> CHECKLIST_PATTERN
        CHECKLIST_REGEX_LINES -> CHECKLIST_LINES_PATTERN
        CHECKLIST_REGEX_LINES_CHECKED -> CHECKLIST_LINES_CHECKED_PATTERN
        CHECKLIST_REGEX_LINES_UNCHECKED -> CHECKLIST_LINES_UNCHECKED_PATTERN
        else -> Pattern.compile(regex, Pattern.MULTILINE)
    }

    /**
     * Replaces each markdown checklist matched by [regex] (CHECKLIST_REGEX or one of the CHECKLIST_REGEX_LINES
     * variants) with a no-break space carrying a [CenteredImageSpan] checkbox tinted with the [color] resource and a
     * [CheckableSpan]. [context] is only read once a checklist matches.
     */
    @JvmStatic
    fun addChecklistSpansForRegexAndColor(
        context: Context?,
        editable: Editable?,
        regex: String,
        color: Int,
        isList: Boolean
    ): Editable {
        if (editable == null) {
            return SpannableStringBuilder("")
        }

        for ((start, end, checkableSpan) in collectChecklistMatches(editable, regex).asReversed()) {
            editable.replace(start, end, CHAR_NO_BREAK_SPACE.toString())

            addCheckboxIcon(context!!, editable, start, checkableSpan.isChecked, color, isList)
            editable.setSpan(checkableSpan, start, start + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        return editable
    }

    /**
     * Converts a note's checklists for the editor in one pass, front to back, with every icon added afterwards. A
     * replacement moves whatever follows it: the editor's layout reflows the paragraph of every [CenteredImageSpan]
     * that moves, and every span that moves is reported to the text's watchers. Either done for each pair of checklists
     * freezes a long list as it opens.
     */
    @JvmStatic
    fun addEditorChecklistSpans(context: Context, editable: Editable, checkedColor: Int, uncheckedColor: Int) {
        val checked = collectChecklistMatches(editable, CHECKLIST_REGEX_LINES_CHECKED)
        val boxes = (checked.map { it to checkedColor } +
            uncheckedAfter(editable, checked).map { it to uncheckedColor })
            .sortedBy { it.first.start }

        var removed = 0
        for ((match, _) in boxes) {
            editable.replace(match.start - removed, match.end - removed, checkbox(match.checkableSpan))
            removed += match.end - match.start - 1
        }
        for ((match, color) in boxes) {
            val start = editable.getSpanStart(match.checkableSpan)
            addCheckboxIcon(context, editable, start, match.checkableSpan.isChecked, color, false)
        }
    }

    /**
     * The unchecked checklists, matched in the text as it reads once the [checked] ones are boxes, since a box counts
     * as space before a marker that follows it. A plain space stands for the box: Android's \s matches the no-break
     * space a box is made of, the JVM's does not. The offsets are those of [text] as it is now.
     */
    private fun uncheckedAfter(text: CharSequence, checked: List<ChecklistMatch>): List<ChecklistMatch> {
        val boxed = StringBuilder(text.length)
        var copied = 0
        for (match in checked) {
            boxed.append(text, copied, match.start).append(' ')
            copied = match.end
        }
        boxed.append(text, copied, text.length)

        var next = 0
        var removed = 0
        return collectChecklistMatches(boxed, CHECKLIST_REGEX_LINES_UNCHECKED).map { match ->
            while (next < checked.size && checked[next].start - removed < match.start) {
                removed += checked[next].end - checked[next].start - 1
                next++
            }
            match.copy(start = match.start + removed, end = match.end + removed)
        }
    }

    /**
     * The character that stands for a checklist, already carrying its [checkableSpan]. As one change the two cannot be
     * parted by something that throws while the editor hears of it, which would save the line without its marker.
     */
    private fun checkbox(checkableSpan: CheckableSpan) = SpannableString(CHAR_NO_BREAK_SPACE.toString()).apply {
        setSpan(checkableSpan, 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun addCheckboxIcon(
        context: Context,
        editable: Editable,
        start: Int,
        isChecked: Boolean,
        color: Int,
        isList: Boolean
    ) {
        var iconDrawable = ContextCompat.getDrawable(
            context,
            when {
                isChecked && isList -> R.drawable.ic_checkbox_list_checked_24dp
                isChecked -> R.drawable.ic_checkbox_editor_checked_24dp
                isList -> R.drawable.ic_checkbox_list_unchecked_24dp
                else -> R.drawable.ic_checkbox_editor_unchecked_24dp
            }
        )
        iconDrawable = DrawableUtils.tintDrawableWithResource(context, iconDrawable, color)
        val iconSize = DisplayUtils.getChecklistIconSize(context, isList)
        iconDrawable!!.setBounds(0, 0, iconSize, iconSize)

        val imageSpan = CenteredImageSpan(context, iconDrawable)
        editable.setSpan(imageSpan, start, start + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /**
     * Replaces each markdown checklist matched by [regex] (CHECKLIST_REGEX or one of the CHECKLIST_REGEX_LINES
     * variants) with a ballot box character carrying a [CheckableSpan].
     */
    @JvmStatic
    fun addChecklistUnicodeSpansForRegex(editable: Editable?, regex: String): Editable {
        if (editable == null) {
            return SpannableStringBuilder("")
        }

        for ((start, end, checkableSpan) in collectChecklistMatches(editable, regex).asReversed()) {
            editable.replace(
                start,
                end,
                if (checkableSpan.isChecked) CHAR_BALLOT_BOX_CHECK.toString() else CHAR_BALLOT_BOX.toString()
            )
            editable.setSpan(checkableSpan, start, start + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        return editable
    }

    /**
     * Reads every checklist of [editable] before any of them is replaced. The [java.util.regex.Matcher] keeps reading
     * the buffer it was handed, so replacing a match while it iterates shrinks the text out from under it and the next
     * [java.util.regex.Matcher.find] runs off the end. Collecting first also drops the positionAdjustment rebasing:
     * applying the matches back to front leaves every earlier match at the offsets it was collected with.
     */
    private fun collectChecklistMatches(editable: CharSequence, regex: String): List<ChecklistMatch> {
        val matches = mutableListOf<ChecklistMatch>()
        val matcher = patternFor(regex).matcher(editable)

        while (matcher.find()) {
            val match: String? = matcher.group(2)
            if (match == null) {
                continue
            }

            var start = matcher.start()
            val leadingSpaces: String? = matcher.group(1)
            if (!leadingSpaces.isNullOrEmpty()) {
                start += leadingSpaces.length
            }

            val end = matcher.end()
            if (end > editable.length) {
                continue
            }

            val checkableSpan = CheckableSpan()
            checkableSpan.isChecked = match.contains("x") || match.contains("X")
            matches.add(ChecklistMatch(start, end, checkableSpan))
        }

        return matches
    }

    private data class ChecklistMatch(val start: Int, val end: Int, val checkableSpan: CheckableSpan)
}
