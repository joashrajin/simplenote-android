package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pastes checklist lines over a selected checkbox, with the editor's own paste and its layout on screen. A box that
 * arrives as a bare no-break space, as the system copies one, leaves the box it replaces its [CheckableSpan], which the
 * platform stretches over everything pasted. The editor's own copy sends markdown, which
 * [SimplenoteEditTextChecklistClipboardTest] pastes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [23, 29, 35])
class SimplenoteEditTextPasteOverCheckboxTest {
    private val app: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun aLinePastedOverABoxIsSavedWhole() {
        val editText = editor("- [ ] milk\n- [ ] eggs")

        pasteOverBox(editText, copyFrom = 0, copyTo = 6, box = 7)

        assertEquals("\u00a0 milk\n\u00a0 milk eggs", editText.text.toString())
        assertSaved(editText, "- [ ] milk\n- [ ] milk eggs")
    }

    @Test
    fun aBoxPastedOverKeepsItsOwnState() {
        val editText = editor("- [ ] milk\n- [x] eggs")

        pasteOverBox(editText, copyFrom = 0, copyTo = 6, box = 7)

        assertSaved(editText, "- [ ] milk\n- [x] milk eggs")
    }

    @Test
    fun aLinePastedWithItsLineBreakOverABoxIsSavedWhole() {
        val editText = editor("- [ ] milk\n- [ ] eggs")

        pasteOverBox(editText, copyFrom = 0, copyTo = 7, box = 7)

        // The line break continues the list, as Enter does, in front of the space that followed the old box.
        assertSaved(editText, "- [ ] milk\n- [ ] milk\n- [ ]  eggs")
    }

    @Test
    fun severalLinesPastedOverABoxAreSavedWhole() {
        val editText = editor("- [ ] milk\n- [ ] tea\n- [ ] eggs")

        pasteOverBox(editText, copyFrom = 0, copyTo = 12, box = 13)

        // Only the first line lands on the box. The clipboard keeps no CheckableSpan, so the second one's is bare.
        assertSaved(editText, "- [ ] milk\n- [ ] tea\n- [ ] milk\n\u00a0 tea eggs")
    }

    @Test
    fun undoAndRedoOfALinePastedOverABoxKeepTheTextAndTheBoxes() {
        val editText = editor("- [ ] milk\n- [x] eggs")
        pasteOverBox(editText, copyFrom = 0, copyTo = 6, box = 7)
        assertSaved(editText, "- [ ] milk\n- [x] milk eggs")

        repeat(2) {
            assertTrue(editText.onTextContextMenuItem(android.R.id.undo))
            assertSaved(editText, "- [ ] milk\n- [x] eggs")

            assertTrue(editText.onTextContextMenuItem(android.R.id.redo))
            assertSaved(editText, "- [ ] milk\n- [x] milk eggs")
        }
    }

    @Test
    fun typingInsideTextPastedOverABoxIsSaved() {
        val editText = editor("- [ ] milk\n- [ ] eggs")
        pasteOverBox(editText, copyFrom = 0, copyTo = 6, box = 7)

        editText.setSelection(11)
        editText.onCreateInputConnection(EditorInfo())!!.commitText("n", 1)

        assertSaved(editText, "- [ ] milk\n- [ ] minlk eggs")
    }

    @Test
    fun theIconOfABoxPastedOverDoesNotCoverThePastedText() {
        val editText = editor("- [ ] milk\n- [ ] eggs")
        val text = editText.text!!
        val icon = text.getSpans(7, 8, CenteredImageSpan::class.java).single()

        pasteOverBox(editText, copyFrom = 0, copyTo = 6, box = 7)

        // Before the icon window gets to update: it leaves a box alone that has an icon.
        assertEquals(7 to 8, text.getSpanStart(icon) to text.getSpanEnd(icon))
        val layout = editText.layout
        assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
        val copied = layout.getPrimaryHorizontal(6) - layout.getPrimaryHorizontal(2)
        assertTrue("Expected the copied text to have a width", copied > 0)
        assertEquals(copied, layout.getPrimaryHorizontal(13) - layout.getPrimaryHorizontal(9), 0.5f)
    }

    /** Puts [copyFrom] to [copyTo] on the clipboard as it reads, selects only the box at [box], and pastes. */
    private fun pasteOverBox(editText: SimplenoteEditText, copyFrom: Int, copyTo: Int, box: Int) {
        val copied = editText.text!!.substring(copyFrom, copyTo)
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, copied))
        editText.setSelection(box, box + 1)
        assertTrue(editText.onTextContextMenuItem(android.R.id.paste))
    }

    /** Checks what would be saved, and that every box and its icon take up one character. */
    private fun assertSaved(editText: SimplenoteEditText, expected: String) {
        assertEquals(expected, editText.plainTextContent)
        shadowOf(Looper.getMainLooper()).idle()
        val boxes = ranges(editText, CheckableSpan::class.java)
        assertEquals(boxes.map { it.first to it.first + 1 }, boxes)
        assertEquals(boxes, ranges(editText, CenteredImageSpan::class.java))
    }

    private fun ranges(editText: SimplenoteEditText, type: Class<*>): List<Pair<Int, Int>> {
        val text = editText.text!!
        return text.getSpans(0, text.length, type)
            .map { text.getSpanStart(it) to text.getSpanEnd(it) }
            .sortedBy { it.first }
    }

    /** The note editor's own layout, on screen and focused, wired the way NoteEditorFragment wires it. */
    private fun editor(content: String): SimplenoteEditText {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val scroll = activity.layoutInflater.inflate(R.layout.fragment_note_editor, null) as NestedScrollView
        val editText = scroll.findViewById<SimplenoteEditText>(R.id.note_content)
        editText.setText(content)
        activity.setContentView(scroll, FrameLayout.LayoutParams(WIDTH, HEIGHT))
        editText.processChecklistsOutsideUndoHistory()
        val typing = ChecklistTyping(editText)
        editText.addOnSelectionChangedListener { _, selEnd -> typing.cursorPosition = selEnd }
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) =
                typing.onTextChanged(this, start, count)

            override fun afterTextChanged(editable: Editable) = typing.afterTextChanged(editable)
        })
        assertTrue(editText.requestFocus())
        shadowOf(Looper.getMainLooper()).idle()
        return editText
    }

    private companion object {
        const val WIDTH = 480
        const val HEIGHT = 640
    }
}
