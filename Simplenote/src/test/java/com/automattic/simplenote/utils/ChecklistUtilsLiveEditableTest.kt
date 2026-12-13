package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import android.text.Editable
import android.text.Spannable
import android.text.SpannableStringBuilder
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.widgets.CenteredImageSpan
import com.automattic.simplenote.widgets.CheckableSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The editor, the note list and the widgets hand these functions the live [SpannableStringBuilder] of a note, so the
 * Matcher keeps reading a buffer that every replacement shrinks underneath it. They pin that a note holding more than
 * one checklist is converted completely instead of throwing IndexOutOfBoundsException halfway through.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ChecklistUtilsLiveEditableTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun everyUncheckedChecklistOfANoteIsConverted() {
        val editable = SpannableStringBuilder("- [ ] a\n- [ ] b")

        addSpans(editable, ChecklistUtils.CHECKLIST_REGEX_LINES_UNCHECKED)

        assertEquals("\u00a0 a\n\u00a0 b", editable.toString())
        assertCheckboxes(editable, 0 to false, 4 to false)
        assertIconsAt(editable, 0, 4)
    }

    @Test
    fun aLongerChecklistNoteIsConvertedCompletely() {
        val editable = SpannableStringBuilder("- [ ] one\n- [ ] two\n- [ ] three")

        addSpans(editable, ChecklistUtils.CHECKLIST_REGEX_LINES)

        assertEquals("\u00a0 one\n\u00a0 two\n\u00a0 three", editable.toString())
        assertCheckboxes(editable, 0 to false, 6 to false, 12 to false)
        assertIconsAt(editable, 0, 6, 12)
    }

    @Test
    fun checkedAndUncheckedChecklistsOfOneNoteKeepTheirState() {
        val editable = SpannableStringBuilder("- [ ] one\n- [x] two\n- [X] three")

        addSpans(editable, ChecklistUtils.CHECKLIST_REGEX_LINES)

        assertEquals("\u00a0 one\n\u00a0 two\n\u00a0 three", editable.toString())
        assertCheckboxes(editable, 0 to false, 6 to true, 12 to true)
    }

    @Test
    fun everyMidLineMarkerIsConvertedAtItsShiftedOffset() {
        val editable = SpannableStringBuilder("a - [ ] b - [x] c\n- [X] d")

        addSpans(editable, ChecklistUtils.CHECKLIST_REGEX, isList = false)

        assertEquals("a \u00a0 b \u00a0 c\n\u00a0 d", editable.toString())
        assertCheckboxes(editable, 2 to false, 6 to true, 10 to true)
    }

    @Test
    fun leadingWhitespaceOfLaterMatchesStaysBeforeTheirCheckbox() {
        val editable = SpannableStringBuilder("  - [x] a\n\t-\t[ ] b\n    -  [X] c\nd")

        addSpans(editable, ChecklistUtils.CHECKLIST_REGEX_LINES)

        assertEquals("  \u00a0 a\n\t\u00a0 b\n    \u00a0 c\nd", editable.toString())
        assertCheckboxes(editable, 2 to true, 7 to false, 15 to true)
    }

    @Test
    fun unicodeSpansConvertEveryChecklistOfANote() {
        val editable = SpannableStringBuilder("- [ ] a\n  - [x] b\n- [] c - [X] d")

        val result = ChecklistUtils.addChecklistUnicodeSpansForRegex(
            editable,
            ChecklistUtils.CHECKLIST_REGEX
        )

        assertSame(editable, result)
        assertEquals("\u2610 a\n  \u2611 b\n\u2610 c \u2611 d", editable.toString())
        assertCheckboxes(editable, 0 to false, 6 to true, 10 to false, 14 to true)
    }

    private fun addSpans(editable: SpannableStringBuilder, regex: String, isList: Boolean = true): Editable {
        val result = ChecklistUtils.addChecklistSpansForRegexAndColor(context, editable, regex, R.color.blue_50, isList)
        assertSame(editable, result)
        return result
    }

    private fun assertCheckboxes(editable: Editable, vararg expected: Pair<Int, Boolean>) {
        val checkables = editable.getSpans(0, editable.length, CheckableSpan::class.java)
            .sortedBy { editable.getSpanStart(it) }
        assertEquals(expected.toList(), checkables.map { editable.getSpanStart(it) to it.isChecked })
        for (span in checkables) {
            assertEquals(editable.getSpanStart(span) + 1, editable.getSpanEnd(span))
            assertEquals(Spannable.SPAN_EXCLUSIVE_EXCLUSIVE, editable.getSpanFlags(span))
        }
    }

    private fun assertIconsAt(editable: Editable, vararg expectedStarts: Int) {
        val icons = editable.getSpans(0, editable.length, CenteredImageSpan::class.java)
            .sortedBy { editable.getSpanStart(it) }
        assertEquals(expectedStarts.toList(), icons.map { editable.getSpanStart(it) })
        for (start in expectedStarts) {
            assertEquals(ChecklistUtils.CHAR_NO_BREAK_SPACE, editable[start])
        }
    }
}