package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.text.Spannable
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

    @Test
    fun exportScalesNearLinearlyFrom1000To2000Checkboxes() {
        val editText1000 = directChecklistEditText(1_000)
        val editText2000 = directChecklistEditText(2_000)

        // Warm up JIT
        repeat(5) {
            editText1000.plainTextContent
            editText2000.plainTextContent
            editText1000.previewTextContent
            editText2000.previewTextContent
        }

        val plain1000Ns = medianNanos(20) { editText1000.plainTextContent }
        val plain2000Ns = medianNanos(20) { editText2000.plainTextContent }
        val preview1000Ns = medianNanos(20) { editText1000.previewTextContent }
        val preview2000Ns = medianNanos(20) { editText2000.previewTextContent }

        val plainRatio = plain2000Ns.toDouble() / plain1000Ns.coerceAtLeast(1L).toDouble()
        val previewRatio = preview2000Ns.toDouble() / preview1000Ns.coerceAtLeast(1L).toDouble()

        println(
            "Checklist export median (20 iters): " +
                "plain 1000=${plain1000Ns / 1_000_000.0}ms, " +
                "plain 2000=${plain2000Ns / 1_000_000.0}ms (ratio=${"%.2f".format(plainRatio)}x); " +
                "preview 1000=${preview1000Ns / 1_000_000.0}ms, " +
                "preview 2000=${preview2000Ns / 1_000_000.0}ms (ratio=${"%.2f".format(previewRatio)}x)"
        )

        assertTrue(
            "Expected plainTextContent 2000/1000 ratio < 3.5x (near linear), was ${"%.2f".format(plainRatio)}x " +
                "(1000=${plain1000Ns}ns, 2000=${plain2000Ns}ns)",
            plainRatio < 3.5
        )
        assertTrue(
            "Expected previewTextContent 2000/1000 ratio < 3.5x (near linear), was ${"%.2f".format(previewRatio)}x " +
                "(1000=${preview1000Ns}ns, 2000=${preview2000Ns}ns)",
            previewRatio < 3.5
        )
    }

    private fun editText(content: String) = SimplenoteEditText(context).also {
        it.setText(content)
        it.setOnChecklistErrorListener { error -> errors += error }
    }

    private fun checkedListText(content: String) = editText(content).also {
        it.processChecklists()
    }

    private fun directChecklistEditText(count: Int): SimplenoteEditText {
        val textBuilder = StringBuilder(count * 16)
        val offsets = IntArray(count)
        for (i in 0 until count) {
            if (i > 0) {
                textBuilder.append('\n')
            }
            offsets[i] = textBuilder.length
            textBuilder.append(ChecklistUtils.CHAR_NO_BREAK_SPACE).append(" Item ").append(i)
        }
        val editText = editText(textBuilder.toString())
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

    private fun medianNanos(iterations: Int, block: () -> String): Long {
        val samples = LongArray(iterations)
        for (i in 0 until iterations) {
            val start = System.nanoTime()
            val result = block()
            val elapsed = System.nanoTime() - start
            assertTrue(result.isNotEmpty())
            samples[i] = elapsed
        }
        samples.sort()
        return samples[iterations / 2]
    }
}