package com.automattic.simplenote.utils

import android.content.Context
import android.text.Editable
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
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
     * Converts checklist [CheckableSpan] runs or raw markdown checklist markers in [text] into
     * localized spoken labels ("Checked" / "Unchecked") for accessibility announcements.
     */
    @JvmStatic
    fun toSpokenText(context: Context, text: CharSequence?): String {
        if (text.isNullOrEmpty()) {
            return ""
        }

        val checkedLabel by lazy(LazyThreadSafetyMode.NONE) {
            context.getString(R.string.checklist_item_checked)
        }
        val uncheckedLabel by lazy(LazyThreadSafetyMode.NONE) {
            context.getString(R.string.checklist_item_unchecked)
        }

        val afterSpans: CharSequence = if (text is Spanned) {
            val spans = text.getSpans(0, text.length, CheckableSpan::class.java)
                .mapNotNull { span ->
                    val start = text.getSpanStart(span)
                    val end = text.getSpanEnd(span)
                    if (start >= 0 && end > start) Triple(start, end, span.isChecked) else null
                }
                .sortedBy { it.first }
            if (spans.isEmpty()) {
                text
            } else {
                replaceRangesWithSpokenLabels(text, spans, checkedLabel, uncheckedLabel)
            }
        } else {
            text
        }

        val matches = collectChecklistMatches(afterSpans, CHECKLIST_REGEX)
        if (matches.isEmpty()) {
            return afterSpans.toString()
        }

        val ranges = matches.map { Triple(it.start, it.end, it.checkableSpan.isChecked) }
        return replaceRangesWithSpokenLabels(afterSpans, ranges, checkedLabel, uncheckedLabel)
    }

    private fun replaceRangesWithSpokenLabels(
        source: CharSequence,
        ranges: List<Triple<Int, Int, Boolean>>,
        checkedLabel: String,
        uncheckedLabel: String,
    ): String {
        val result = StringBuilder(source.length + ranges.size * 10)
        var cursor = 0
        for ((start, end, isChecked) in ranges) {
            if (start < cursor) {
                continue
            }
            result.append(source, cursor, start)
            result.append(if (isChecked) checkedLabel else uncheckedLabel)
            if (end < source.length && !source[end].isWhitespace()) {
                result.append(' ')
            }
            cursor = end
        }
        result.append(source, cursor, source.length)
        return result.toString()
    }

    /**
     * Converts a note's checklists for the editor in one pass, front to back, with every icon added afterwards. A
     * replacement moves whatever follows it: the editor's layout reflows the paragraph of every [CenteredImageSpan]
     * that moves, and every span that moves is reported to the text's watchers. Either done for each pair of checklists
     * freezes a long list as it opens.
     */
    @JvmStatic
    fun addEditorChecklistSpans(context: Context, editable: Editable, checkedColor: Int, uncheckedColor: Int) {
        addEditorChecklistSpans(context, editable, checkedColor, uncheckedColor, 0, editable.length)
    }

    @JvmStatic
    fun addEditorChecklistSpans(
        context: Context,
        editable: Editable,
        checkedColor: Int,
        uncheckedColor: Int,
        rangeStart: Int = 0,
        rangeEnd: Int = editable.length,
        iconLimit: Int = editable.length,
        beforeReplace: (() -> Unit)? = null
    ): Int = addEditorChecklistSpans(
        context = context,
        editable = editable,
        checkedColor = checkedColor,
        uncheckedColor = uncheckedColor,
        rangeStart = rangeStart,
        rangeEnd = rangeEnd,
        iconLimitProvider = { iconLimit },
        beforeReplace = beforeReplace
    )

    internal fun addEditorChecklistSpans(
        context: Context,
        editable: Editable,
        checkedColor: Int,
        uncheckedColor: Int,
        rangeStart: Int = 0,
        rangeEnd: Int = editable.length,
        iconLimitProvider: () -> Int,
        onIconsLeftOut: (count: Int) -> Unit = {},
        beforeReplace: (() -> Unit)? = null
    ): Int {
        val safeStart = rangeStart.coerceIn(0, editable.length)
        val safeEnd = rangeEnd.coerceIn(safeStart, editable.length)
        if (safeStart == safeEnd) {
            return 0
        }

        val checked = collectChecklistMatches(editable, CHECKLIST_REGEX_LINES_CHECKED, safeStart, safeEnd)
        val unchecked = uncheckedAfter(editable, checked, safeStart, safeEnd)
        if (checked.isEmpty() && unchecked.isEmpty()) {
            return 0
        }

        val boxes = (checked.map { it to checkedColor } + unchecked.map { it to uncheckedColor })
            .sortedBy { it.first.start }

        beforeReplace?.invoke()

        var removed = 0
        for ((match, _) in boxes) {
            editable.replace(match.start - removed, match.end - removed, checkbox(match.checkableSpan))
            removed += match.end - match.start - 1
        }
        for ((index, box) in boxes.withIndex()) {
            val (match, color) = box
            val start = editable.getSpanStart(match.checkableSpan)
            if (start < 0) {
                continue
            }
            if (start > iconLimitProvider()) {
                onIconsLeftOut(boxes.size - index)
                break
            }
            addCheckboxIcon(context, editable, start, match.checkableSpan.isChecked, color, false)
        }
        return boxes.size
    }

    /**
     * The unchecked checklists, matched in the text as it reads once the [checked] ones are boxes, since a box counts
     * as space before a marker that follows it. A plain space stands for the box: Android's \s matches the no-break
     * space a box is made of, the JVM's does not. The offsets are those of [text] as it is now.
     */
    private fun uncheckedAfter(
        text: CharSequence,
        checked: List<ChecklistMatch>,
        rangeStart: Int,
        rangeEnd: Int
    ): List<ChecklistMatch> {
        if (checked.isEmpty()) {
            return collectChecklistMatches(text, CHECKLIST_REGEX_LINES_UNCHECKED, rangeStart, rangeEnd)
        }

        val boxed = StringBuilder(rangeEnd - rangeStart)
        var copied = rangeStart
        for (match in checked) {
            boxed.append(text, copied, match.start).append(' ')
            copied = match.end
        }
        boxed.append(text, copied, rangeEnd)

        var next = 0
        var removed = 0
        return collectChecklistMatches(boxed, CHECKLIST_REGEX_LINES_UNCHECKED).map { match ->
            while (next < checked.size && checked[next].start - rangeStart - removed < match.start) {
                removed += checked[next].end - checked[next].start - 1
                next++
            }
            match.copy(start = rangeStart + match.start + removed, end = rangeStart + match.end + removed)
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
    private fun collectChecklistMatches(
        editable: CharSequence,
        regex: String,
        rangeStart: Int = 0,
        rangeEnd: Int = editable.length
    ): List<ChecklistMatch> {
        val safeStart = rangeStart.coerceIn(0, editable.length)
        val safeEnd = rangeEnd.coerceIn(safeStart, editable.length)
        if (safeStart == safeEnd) {
            return emptyList()
        }

        var matches: MutableList<ChecklistMatch>? = null
        val matcher = patternFor(regex).matcher(editable)
        matcher.region(safeStart, safeEnd)
        matcher.useTransparentBounds(true)
        matcher.useAnchoringBounds(false)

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
            if (matches == null) {
                matches = mutableListOf()
            }
            matches.add(ChecklistMatch(start, end, checkableSpan))
        }

        return matches ?: emptyList()
    }

    private data class ChecklistMatch(val start: Int, val end: Int, val checkableSpan: CheckableSpan)
}
