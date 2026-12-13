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
     * Converts the checked and then the unchecked checklists of a note for the editor. No icon is added before every
     * marker has been replaced: a replacement moves the spans after it, and the editor's layout reflows the paragraph
     * of every [CenteredImageSpan] that moves, so icons added along the way cost a reflow for every pair of checklists
     * and a long list freezes the note as it opens.
     */
    @JvmStatic
    fun addEditorChecklistSpans(context: Context, editable: Editable, checkedColor: Int, uncheckedColor: Int) {
        val checked = replaceWithCheckables(editable, CHECKLIST_REGEX_LINES_CHECKED)
        val unchecked = replaceWithCheckables(editable, CHECKLIST_REGEX_LINES_UNCHECKED)

        for ((checkableSpans, color) in listOf(checked to checkedColor, unchecked to uncheckedColor)) {
            for (checkableSpan in checkableSpans) {
                val start = editable.getSpanStart(checkableSpan)
                // A replacement that covers a checkbox removes its span.
                if (start >= 0) {
                    addCheckboxIcon(context, editable, start, checkableSpan.isChecked, color, false)
                }
            }
        }
    }

    /**
     * Replaces each checklist matched by [regex] with a no-break space carrying a [CheckableSpan], which follows its
     * text through later replacements. It goes front to back so that the pass shifts none of its own spans.
     */
    private fun replaceWithCheckables(editable: Editable, regex: String): List<CheckableSpan> {
        var removed = 0
        return collectChecklistMatches(editable, regex).map { (start, end, checkableSpan) ->
            editable.replace(start - removed, end - removed, checkbox(checkableSpan))
            removed += end - start - 1
            checkableSpan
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
