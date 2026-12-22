package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.text.Editable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the content export of SimplenoteEditText: getPlainTextContent() and getPreviewTextContent() replace each
 * CheckableSpan with its markdown (or preview markdown) counterpart without touching the editor text, and
 * fixLineSpacing() restores the line spacing it resets. Each note here has at most one checked and one unchecked
 * marker so that each regex pass of processChecklists() has a single match (see the ProcessChecklists test).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextContentExportTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
    private val errors = mutableListOf<Throwable>()

    @After
    fun noChecklistErrors() {
        assertEquals(emptyList<Throwable>(), errors)
    }

    @Test
    fun plainTextContentExportsUncheckedChecklistAsMarkdown() {
        val editText = checkedListText("- [ ] Todo")

        assertEquals("- [ ] Todo", editText.plainTextContent)
    }

    @Test
    fun plainTextContentExportsCheckedChecklistAsMarkdown() {
        val editText = checkedListText("- [x] Done")

        assertEquals("- [x] Done", editText.plainTextContent)
    }

    @Test
    fun plainTextContentLeavesTextWithoutChecklistsUnchanged() {
        val editText = editText("Title\nBody")

        assertEquals("Title\nBody", editText.plainTextContent)
    }

    @Test
    fun plainTextContentKeepsOrderAndNewlinesOfMixedChecklists() {
        val editText = checkedListText("- [ ] Todo\n- [x] Done\nBody")

        assertEquals("- [ ] Todo\n- [x] Done\nBody", editText.plainTextContent)
    }

    @Test
    fun plainTextContentReturnsEmptyStringForEmptyText() {
        assertEquals("", editText("").plainTextContent)
    }

    @Test
    fun plainTextContentDoesNotModifyTheEditorText() {
        val editText = checkedListText("- [ ] Todo")

        editText.plainTextContent

        assertEquals("\u00a0 Todo", editText.text.toString())
    }

    @Test
    fun previewTextContentExportsCheckedChecklistAsVectorCrossProduct() {
        val editText = checkedListText("- [x] Done")

        assertEquals("- [\u2a2f] Done", editText.previewTextContent)
    }

    @Test
    fun previewTextContentExportsUncheckedChecklistAsMarkdown() {
        val editText = checkedListText("- [ ] Todo")

        assertEquals("- [ ] Todo", editText.previewTextContent)
    }

    @Test
    fun previewTextContentLeavesTextWithoutChecklistsUnchanged() {
        val editText = editText("Title\nBody")

        assertEquals("Title\nBody", editText.previewTextContent)
    }

    @Test
    fun previewTextContentKeepsOrderAndNewlinesOfMixedChecklists() {
        val editText = checkedListText("- [ ] Todo\n- [x] Done\nBody")

        assertEquals("- [ ] Todo\n- [\u2a2f] Done\nBody", editText.previewTextContent)
    }

    @Test
    fun previewTextContentReturnsEmptyStringForEmptyText() {
        assertEquals("", editText("").previewTextContent)
    }

    @Test
    fun previewTextContentDoesNotModifyTheEditorText() {
        val editText = checkedListText("- [x] Done")

        editText.previewTextContent

        assertEquals("\u00a0 Done", editText.text.toString())
    }

    @Test
    fun exportMarkersMatchTheChecklistUtilsConstants() {
        val unchecked = checkedListText("- [ ] Todo")
        val checked = checkedListText("- [x] Done")

        assertEquals(ChecklistUtils.UNCHECKED_MARKDOWN + " Todo", unchecked.plainTextContent)
        assertEquals(ChecklistUtils.CHECKED_MARKDOWN + " Done", checked.plainTextContent)
        assertEquals(ChecklistUtils.UNCHECKED_MARKDOWN + " Todo", unchecked.previewTextContent)
        assertEquals(ChecklistUtils.CHECKED_MARKDOWN_PREVIEW + " Done", checked.previewTextContent)
    }

    @Test
    fun fixLineSpacingKeepsDefaultLineSpacing() {
        val editText = editText("Title")

        editText.fixLineSpacing()

        assertEquals(0.0f, editText.lineSpacingExtra, 0.0f)
        assertEquals(1.0f, editText.lineSpacingMultiplier, 0.0f)
    }

    @Test
    fun fixLineSpacingRestoresCustomLineSpacing() {
        val editText = editText("Title")
        editText.setLineSpacing(4.0f, 1.2f)

        editText.fixLineSpacing()

        assertEquals(4.0f, editText.lineSpacingExtra, 0.0f)
        assertEquals(1.2f, editText.lineSpacingMultiplier, 0.0f)
    }

    @Test
    fun fixLineSpacingDoesNotModifyTheText() {
        val editText = checkedListText("- [ ] Todo")

        editText.fixLineSpacing()

        assertEquals("\u00a0 Todo", editText.text.toString())
    }

    @Test
    fun plainAndPreviewTextContentExportLongChecklistsAccurately() {
        for (count in listOf(500, 2_000)) {
            val editText = directChecklistEditText(count)
            val expectedPlain = expectedChecklistContent(count, ChecklistUtils.CHECKED_MARKDOWN)
            val expectedPreview = expectedChecklistContent(count, ChecklistUtils.CHECKED_MARKDOWN_PREVIEW)
            val editorTextBefore = editText.text.toString()

            assertEquals(expectedPlain, editText.plainTextContent)
            assertEquals(expectedPreview, editText.previewTextContent)
            assertEquals(editorTextBefore, editText.text.toString())
            assertEquals(
                count,
                editText.text.getSpans(0, editText.text.length, CheckableSpan::class.java).size
            )
        }
    }

    @Test
    fun exportHandlesUnsortedSpanInsertionOrder() {
        val editText = editText("\u00a0 First\n\u00a0 Second\n\u00a0 Third")
        val editable = editText.text
        val thirdSpan = CheckableSpan().apply { isChecked = true }
        val firstSpan = CheckableSpan().apply { isChecked = false }
        val secondSpan = CheckableSpan().apply { isChecked = true }

        val secondStart = "\u00a0 First\n".length
        val thirdStart = "\u00a0 First\n\u00a0 Second\n".length

        editable.setSpan(thirdSpan, thirdStart, thirdStart + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(firstSpan, 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(secondSpan, secondStart, secondStart + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        assertEquals("- [ ] First\n- [x] Second\n- [x] Third", editText.plainTextContent)
        assertEquals("- [ ] First\n- [\u2a2f] Second\n- [\u2a2f] Third", editText.previewTextContent)
        assertEquals("\u00a0 First\n\u00a0 Second\n\u00a0 Third", editText.text.toString())
    }

    @Test
    fun exportHandlesAdjacentCheckboxes() {
        val editText = editText("\u00a0\u00a0\u00a0 tail")
        val editable = editText.text
        editable.setSpan(CheckableSpan().apply { isChecked = false }, 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(CheckableSpan().apply { isChecked = true }, 1, 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(CheckableSpan().apply { isChecked = false }, 2, 3, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        assertEquals("- [ ]- [x]- [ ] tail", editText.plainTextContent)
        assertEquals("- [ ]- [\u2a2f]- [ ] tail", editText.previewTextContent)
    }

    @Test
    fun exportHandlesZeroLengthSpans() {
        val editText = editText("HelloWorld")
        val editable = editText.text
        editable.setSpan(CheckableSpan().apply { isChecked = false }, 0, 0, Spannable.SPAN_INCLUSIVE_INCLUSIVE)
        editable.setSpan(CheckableSpan().apply { isChecked = true }, 5, 5, Spannable.SPAN_INCLUSIVE_INCLUSIVE)
        editable.setSpan(CheckableSpan().apply { isChecked = false }, 10, 10, Spannable.SPAN_INCLUSIVE_INCLUSIVE)

        assertEquals("- [ ]Hello- [x]World- [ ]", editText.plainTextContent)
        assertEquals("- [ ]Hello- [\u2a2f]World- [ ]", editText.previewTextContent)
    }

    @Test
    fun exportHandlesOverlappingAndDuplicateSpansWithoutCrashOrDuplication() {
        val editText = editText("0123456789")
        val editable = editText.text
        // Duplicate span on [0, 1)
        editable.setSpan(CheckableSpan().apply { isChecked = false }, 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(CheckableSpan().apply { isChecked = true }, 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        // Nested span: [2, 6) contains [3, 5)
        editable.setSpan(CheckableSpan().apply { isChecked = true }, 2, 6, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(CheckableSpan().apply { isChecked = false }, 3, 5, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        // Partially overlapping span: [7, 9) overlaps [8, 10)
        editable.setSpan(CheckableSpan().apply { isChecked = false }, 7, 9, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(CheckableSpan().apply { isChecked = true }, 8, 10, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        assertEquals("- [ ]1- [x]6- [ ]", editText.plainTextContent)
        assertEquals("- [ ]1- [\u2a2f]6- [ ]", editText.previewTextContent)
    }

    /**
     * Counts what an export reads instead of timing it, so a busy machine cannot fail it. Each character outside a
     * checkbox is read once, each checkbox is looked up once, and no other span is read: a styled copy of the note,
     * whose text moves again for every checkbox replaced in it, has to read them all.
     */
    @Test
    fun exportScalesNearLinearlyFrom1000To2000Checkboxes() {
        val note1000 = countingChecklistEditText(1_000)
        val note2000 = countingChecklistEditText(2_000)

        for (export in listOf(SimplenoteEditText::plainTextContent, SimplenoteEditText::previewTextContent)) {
            val reads1000 = countReads(note1000, 1_000, export)
            val reads2000 = countReads(note2000, 2_000, export)
            val ratio = reads2000.toDouble() / reads1000

            assertTrue("Expected ${export.name} 2000/1000 read ratio < 2.5x, was ${ratio}x", ratio < 2.5)
        }
    }

    // Returns how many characters and span positions one export reads.
    private fun countReads(editText: SimplenoteEditText, count: Int, export: (SimplenoteEditText) -> String): Int {
        val editable = editText.text as CountingEditable
        editable.resetCounts()

        assertTrue(export(editText).isNotEmpty())

        assertEquals(editable.length - count, editable.charactersRead)
        assertEquals(listOf<Class<*>?>(CheckableSpan::class.java), editable.spanQueries)
        assertEquals(2 * count, editable.spanPositionsRead)
        return editable.charactersRead + editable.spanPositionsRead
    }

    private fun editText(content: String) = SimplenoteEditText(context).also {
        it.setText(content)
        it.setOnChecklistErrorListener { error -> errors += error }
    }

    private fun checkedListText(content: String) = editText(content).also {
        it.processChecklists()
    }

    private fun countingChecklistEditText(count: Int): SimplenoteEditText =
        directChecklistEditText(count) { content ->
            SimplenoteEditText(context).also {
                it.setEditableFactory(object : Editable.Factory() {
                    override fun newEditable(source: CharSequence): Editable = CountingEditable(source)
                })
                it.setText(content)
            }
        }

    private fun directChecklistEditText(
        count: Int,
        createEditText: (String) -> SimplenoteEditText = ::editText,
    ): SimplenoteEditText {
        val textBuilder = StringBuilder(count * 16)
        val offsets = IntArray(count)
        for (i in 0 until count) {
            if (i > 0) {
                textBuilder.append('\n')
            }
            offsets[i] = textBuilder.length
            textBuilder.append(ChecklistUtils.CHAR_NO_BREAK_SPACE).append(" Item ").append(i)
        }
        val editText = createEditText(textBuilder.toString())
        val editable = editText.text
        for (i in 0 until count) {
            val span = CheckableSpan().apply { isChecked = i % 2 == 1 }
            editable.setSpan(span, offsets[i], offsets[i] + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return editText
    }

    private fun expectedChecklistContent(count: Int, checkedMarker: String): String {
        val builder = StringBuilder(count * 20)
        for (i in 0 until count) {
            if (i > 0) {
                builder.append('\n')
            }
            val marker = if (i % 2 == 1) checkedMarker else ChecklistUtils.UNCHECKED_MARKDOWN
            builder.append(marker).append(" Item ").append(i)
        }
        return builder.toString()
    }

    private class CountingEditable(source: CharSequence) : SpannableStringBuilder(source) {
        var charactersRead = 0
            private set
        var spanPositionsRead = 0
            private set
        val spanQueries = mutableListOf<Class<*>?>()

        fun resetCounts() {
            charactersRead = 0
            spanPositionsRead = 0
            spanQueries.clear()
        }

        override fun get(index: Int): Char {
            charactersRead++
            return super.get(index)
        }

        override fun getChars(start: Int, end: Int, dest: CharArray?, destoff: Int) {
            charactersRead += end - start
            super.getChars(start, end, dest, destoff)
        }

        override fun toString(): String {
            charactersRead += length
            return super.toString()
        }

        override fun <T> getSpans(queryStart: Int, queryEnd: Int, kind: Class<T>?): Array<T> {
            spanQueries.add(kind)
            return super.getSpans(queryStart, queryEnd, kind)
        }

        override fun getSpanStart(what: Any?): Int {
            spanPositionsRead++
            return super.getSpanStart(what)
        }

        override fun getSpanEnd(what: Any?): Int {
            spanPositionsRead++
            return super.getSpanEnd(what)
        }
    }
}
