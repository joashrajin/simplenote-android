package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.After
import org.junit.Assert.assertEquals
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

        assertEquals("- [ ] Todo", editText.getPlainTextContent())
    }

    @Test
    fun plainTextContentExportsCheckedChecklistAsMarkdown() {
        val editText = checkedListText("- [x] Done")

        assertEquals("- [x] Done", editText.getPlainTextContent())
    }

    @Test
    fun plainTextContentLeavesTextWithoutChecklistsUnchanged() {
        val editText = editText("Title\nBody")

        assertEquals("Title\nBody", editText.getPlainTextContent())
    }

    @Test
    fun plainTextContentKeepsOrderAndNewlinesOfMixedChecklists() {
        val editText = checkedListText("- [ ] Todo\n- [x] Done\nBody")

        assertEquals("- [ ] Todo\n- [x] Done\nBody", editText.getPlainTextContent())
    }

    @Test
    fun plainTextContentReturnsEmptyStringForEmptyText() {
        assertEquals("", editText("").getPlainTextContent())
    }

    @Test
    fun plainTextContentDoesNotModifyTheEditorText() {
        val editText = checkedListText("- [ ] Todo")

        editText.getPlainTextContent()

        assertEquals("\u00a0 Todo", editText.text.toString())
    }

    @Test
    fun previewTextContentExportsCheckedChecklistAsVectorCrossProduct() {
        val editText = checkedListText("- [x] Done")

        assertEquals("- [\u2a2f] Done", editText.getPreviewTextContent())
    }

    @Test
    fun previewTextContentExportsUncheckedChecklistAsMarkdown() {
        val editText = checkedListText("- [ ] Todo")

        assertEquals("- [ ] Todo", editText.getPreviewTextContent())
    }

    @Test
    fun previewTextContentLeavesTextWithoutChecklistsUnchanged() {
        val editText = editText("Title\nBody")

        assertEquals("Title\nBody", editText.getPreviewTextContent())
    }

    @Test
    fun previewTextContentKeepsOrderAndNewlinesOfMixedChecklists() {
        val editText = checkedListText("- [ ] Todo\n- [x] Done\nBody")

        assertEquals("- [ ] Todo\n- [\u2a2f] Done\nBody", editText.getPreviewTextContent())
    }

    @Test
    fun previewTextContentReturnsEmptyStringForEmptyText() {
        assertEquals("", editText("").getPreviewTextContent())
    }

    @Test
    fun previewTextContentDoesNotModifyTheEditorText() {
        val editText = checkedListText("- [x] Done")

        editText.getPreviewTextContent()

        assertEquals("\u00a0 Done", editText.text.toString())
    }

    @Test
    fun exportMarkersMatchTheChecklistUtilsConstants() {
        val unchecked = checkedListText("- [ ] Todo")
        val checked = checkedListText("- [x] Done")

        assertEquals(ChecklistUtils.UNCHECKED_MARKDOWN + " Todo", unchecked.getPlainTextContent())
        assertEquals(ChecklistUtils.CHECKED_MARKDOWN + " Done", checked.getPlainTextContent())
        assertEquals(ChecklistUtils.UNCHECKED_MARKDOWN + " Todo", unchecked.getPreviewTextContent())
        assertEquals(ChecklistUtils.CHECKED_MARKDOWN_PREVIEW + " Done", checked.getPreviewTextContent())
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

    private fun editText(content: String) = SimplenoteEditText(context).also {
        it.setText(content)
        it.setOnChecklistErrorListener { error -> errors += error }
    }

    private fun checkedListText(content: String) = editText(content).also {
        it.processChecklists()
    }
}