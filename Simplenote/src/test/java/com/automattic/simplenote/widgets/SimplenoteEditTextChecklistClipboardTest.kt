package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.view.ActionMode
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.textclassifier.TextClassifier
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.MatchOffsetHighlighter
import com.automattic.simplenote.utils.TextHighlighter
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A checkbox is a no-break space with a span that the clipboard drops, so copy and cut put its markdown there. Pasted
 * back, the editor turns that into a checkbox again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [23, 29, 35])
class SimplenoteEditTextChecklistClipboardTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private lateinit var activity: MenuActivity

    @Test
    fun copiedLinesKeepTheirBoxesStatesAndIndentation() {
        val editText = editor(LIST)

        copy(editText, 0, editText.length())

        assertEquals(LIST, clipText())
        assertSaved(editText, LIST)
    }

    @Test
    fun cutLinesPastedElsewhereAreTheSameChecklistAgain() {
        val editText = editor(LIST)

        cut(editText, 0, at(editText, "bread"))
        assertEquals("- [ ] milk\n  - [x] eggs\n", clipText())
        assertSaved(editText, "bread\n")

        paste(editText, editText.length())
        assertSaved(editText, "bread\n- [ ] milk\n  - [x] eggs\n")

        assertUndoneAndRedone(editText, LIST)
    }

    @Test
    fun aCopyFromHalfALineToHalfAnotherKeepsTheBoxBetween() {
        val editText = editor(LIST)

        copy(editText, at(editText, "lk"), at(editText, "gs"))

        assertEquals("lk\n  - [x] eg", clipText())
    }

    @Test
    fun aCheckboxSelectedAloneIsCopiedAndCutAsItsMarkdown() {
        val editText = editor(LIST)
        val box = at(editText, "eggs") - 2

        copy(editText, box, box + 1)
        assertEquals("- [x]", clipText())
        assertSaved(editText, LIST)

        cut(editText, box, box + 1)
        assertEquals("- [x]", clipText())
        assertSaved(editText, "- [ ] milk\n   eggs\nbread\n")
    }

    @Test
    fun aSelectionWithoutACheckboxReachesTheClipboardWithItsStyles() {
        val editText = editor(LIST)
        val start = at(editText, "milk")
        editText.text!!.setSpan(StyleSpan(Typeface.ITALIC), start, start + 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        copy(editText, start, start + 4)

        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text
        assertEquals("milk", clip.toString())
        val styles = (clip as Spanned).getSpans(0, clip.length, StyleSpan::class.java).map { it.style }
        assertEquals(listOf(Typeface.ITALIC), styles)
    }

    @Test
    fun aSelectionThatTouchesACheckboxDoesNotTakeItAlong() {
        val editText = editor(LIST)
        val first = at(editText, "milk") - 2
        val second = at(editText, "eggs") - 2

        copy(editText, first + 1, second)
        assertEquals(" milk\n  ", clipText())

        copy(editText, first, second)
        assertEquals("- [ ] milk\n  ", clipText())

        copy(editText, first + 1, second + 1)
        assertEquals(" milk\n  - [x]", clipText())

        cut(editText, first + 1, second)
        assertSaved(editText, "- [ ]- [x] eggs\nbread\n")
    }

    @Test
    fun aCopyInsideASearchHighlightIsTheSame() {
        val editText = editor(LIST)
        val colors = TextHighlighter(
            activity,
            R.attr.editorSearchHighlightForegroundColor,
            R.attr.editorSearchHighlightBackgroundColor,
        )
        MatchOffsetHighlighter.highlightMatches(editText.text!!, "0 0 ${LIST.indexOf("eggs")} 4", LIST, 0, colors)
        val word = at(editText, "eggs")
        assertEquals(listOf(word to word + 4), ranges(editText, BackgroundColorSpan::class.java))

        copy(editText, word + 1, word + 3)
        assertEquals("gg", clipText())

        copy(editText, word - 2, word + 2)
        assertEquals("- [x] eg", clipText())
    }

    // The heading keeps the selection off the start of the note: Android 9 and 10 do not count one that ends there.
    @Test
    fun aSelectionMadeUpwardsWithShiftAndTheArrowsIsCopiedAndCutByTheKeyboard() {
        val editText = editor("Shopping\n$LIST")
        val anchor = at(editText, "\nbread")
        val lineStart = at(editText, "milk") - 2
        editText.setSelection(anchor)

        holdShift(editText, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MOVE_HOME)
        assertEquals(anchor to lineStart, editText.selectionStart to editText.selectionEnd)

        ctrl(editText, KeyEvent.KEYCODE_C)
        assertEquals("- [ ] milk\n  - [x] eggs", clipText())
        assertEquals(anchor to lineStart, editText.selectionStart to editText.selectionEnd)

        ctrl(editText, KeyEvent.KEYCODE_X)
        assertEquals("- [ ] milk\n  - [x] eggs", clipText())
        assertSaved(editText, "Shopping\n\nbread\n")
    }

    @Test
    fun undoAndRedoAfterACutKeepTheBoxes() {
        for ((from, to, left) in listOf(Triple("", "bread", "bread\n"), Triple("lk", "gs", "- [ ] migs\nbread\n"))) {
            val editText = editor(LIST)
            cut(editText, at(editText, from), at(editText, to))

            repeat(2) {
                undo(editText)
                assertSaved(editText, LIST)

                redo(editText)
                assertSaved(editText, left)
            }
        }
    }

    @Test
    fun undoAndRedoAfterAPasteKeepTheSavedNoteAsShown() {
        val editText = editor(LIST)
        copy(editText, 0, at(editText, "bread"))
        paste(editText, editText.length())
        assertSaved(editText, LIST + "- [ ] milk\n  - [x] eggs\n")

        assertUndoneAndRedone(editText, LIST)
    }

    @Test
    fun aLinePastedIntoTheMiddleOfALineStaysText() {
        val editText = editor(LIST)
        copy(editText, 0, at(editText, "\n"))

        paste(editText, at(editText, "ead"))

        assertSaved(editText, "- [ ] milk\n  - [x] eggs\nbr- [ ] milkead\n")
    }

    @Test
    fun aCopiedLinePastedOverACheckboxReplacesIt() {
        val editText = editor("- [ ] milk\n- [x] eggs")
        copy(editText, 0, at(editText, "\n"))
        val box = at(editText, "eggs") - 2

        editText.setSelection(box, box + 1)
        assertTrue(editText.onTextContextMenuItem(android.R.id.paste))
        assertSaved(editText, "- [ ] milk\n- [ ] milk eggs")

        assertUndoneAndRedone(editText, "- [ ] milk\n- [x] eggs")
    }

    @Test
    fun enterAfterAPastedLineStartsAnItem() {
        val editText = editor(LIST)
        copy(editText, 0, at(editText, "bread"))
        paste(editText, editText.length())

        editText.setSelection(editText.length() - 1)
        editText.onCreateInputConnection(EditorInfo())!!.commitText("\n", 1)

        assertSaved(editText, LIST + "- [ ] milk\n  - [x] eggs\n  - [ ] \n")
    }

    @Test
    fun aSelectionMadeBackwardsIsCopiedTheSame() {
        val editText = editor(LIST)

        copy(editText, at(editText, "gs"), at(editText, "lk"))

        assertEquals("lk\n  - [x] eg", clipText())
    }

    @Test
    fun copyClosesTheSelectionMenuAsTheSystemCopyDoes() {
        for (selected in listOf("milk", "- [ ] milk")) {
            val editText = editor("- [ ] milk\n")
            select(editText, if (selected == "milk") 2 else 0, editText.length() - 1)
            assertTrue(selected, activity.isMenuOpen)

            assertTrue(editText.onTextContextMenuItem(android.R.id.copy))

            assertEquals(selected, clipText())
            assertFalse(selected, activity.isMenuOpen)
            assertEquals(selected, editText.selectionStart, editText.selectionEnd)
        }
    }

    // As with Ctrl+C on a selection made from the keyboard, after an earlier menu has gone.
    @Test
    fun aCopyWithNoMenuOpenKeepsTheSelection() {
        val editText = editor("- [ ] milk\n")
        select(editText, 2, editText.length() - 1)
        editText.text!!.append("bread")
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(activity.isMenuOpen)

        editText.setSelection(0, 6)
        assertTrue(editText.onTextContextMenuItem(android.R.id.copy))

        assertEquals(0 to 6, editText.selectionStart to editText.selectionEnd)
    }

    @Test
    fun nothingIsCutWhenTheClipboardRefusesTheText() {
        val refusing = mock<ClipboardManager> {
            on { setPrimaryClip(any()) } doThrow RuntimeException("too large")
        }
        val editText = editor(LIST) { base ->
            object : ContextWrapper(base) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) refusing else super.getSystemService(name)
            }
        }
        editText.setSelection(0, at(editText, "bread"))

        editText.onTextContextMenuItem(android.R.id.cut)

        assertSaved(editText, LIST)
    }

    /** Twice over, undoes until [before] is back and redoes to the end, checking that what is shown is saved. */
    private fun assertUndoneAndRedone(editText: SimplenoteEditText, before: String) {
        val states = mutableListOf(editText.plainTextContent)
        while (states.last() != before && states.size < 5) {
            undo(editText)
            assertShownIsSaved(editText)
            states += editText.plainTextContent
        }
        assertEquals(before, states.last())

        repeat(2) { round ->
            if (round > 0) {
                for (state in states.drop(1)) {
                    undo(editText)
                    assertSaved(editText, state)
                }
            }
            for (state in states.dropLast(1).reversed()) {
                redo(editText)
                assertSaved(editText, state)
            }
        }
    }

    /** Selects the way an accessibility service does, which opens the system's selection menu. */
    private fun select(editText: SimplenoteEditText, start: Int, end: Int) {
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        }
        // Android 9 and 10 otherwise classify the selection on a background thread before they open the menu.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            editText.setTextClassifier(TextClassifier.NO_OP)
        }
        assertTrue(editText.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun holdShift(editText: SimplenoteEditText, vararg keys: Int) {
        val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        fun send(action: Int, key: Int) = editText.dispatchKeyEvent(KeyEvent(0, 0, action, key, 0, shift))

        send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT)
        for (key in keys) {
            send(KeyEvent.ACTION_DOWN, key)
            send(KeyEvent.ACTION_UP, key)
        }
        send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT)
    }

    private fun ctrl(editText: SimplenoteEditText, key: Int) {
        val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        assertTrue(editText.dispatchKeyShortcutEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0, ctrl)))
        sendClipThroughAParcel()
    }

    private fun at(editText: SimplenoteEditText, found: String) = editText.text.toString().indexOf(found)

    private fun copy(editText: SimplenoteEditText, start: Int, end: Int) {
        editText.setSelection(start, end)
        assertTrue(editText.onTextContextMenuItem(android.R.id.copy))
        sendClipThroughAParcel()
    }

    private fun cut(editText: SimplenoteEditText, start: Int, end: Int) {
        editText.setSelection(start, end)
        assertTrue(editText.onTextContextMenuItem(android.R.id.cut))
        sendClipThroughAParcel()
    }

    private fun paste(editText: SimplenoteEditText, at: Int) {
        editText.setSelection(at)
        assertTrue(editText.onTextContextMenuItem(android.R.id.paste))
    }

    private fun undo(editText: SimplenoteEditText) = assertTrue(editText.onTextContextMenuItem(android.R.id.undo))

    private fun redo(editText: SimplenoteEditText) = assertTrue(editText.onTextContextMenuItem(android.R.id.redo))

    private fun clipText() =
        app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()

    /** The clipboard is in another process, so only spans that can be parcelled survive it. Robolectric's keeps all. */
    private fun sendClipThroughAParcel() {
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        val parcel = Parcel.obtain()
        try {
            clipboard.primaryClip!!.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            clipboard.setPrimaryClip(ClipData.CREATOR.createFromParcel(parcel))
        } finally {
            parcel.recycle()
        }
    }

    private fun assertSaved(editText: SimplenoteEditText, expected: String) {
        assertEquals(expected, editText.plainTextContent)
        assertShownIsSaved(editText)
    }

    /** Every checkbox drawn is one that is saved, and no other character stands where one was. */
    private fun assertShownIsSaved(editText: SimplenoteEditText) {
        shadowOf(Looper.getMainLooper()).idle()
        val text = editText.text!!
        val boxes = ranges(editText, CheckableSpan::class.java)
        assertEquals(boxes, ranges(editText, CenteredImageSpan::class.java))
        assertEquals(boxes.map { it.first }, text.indices.filter { text[it] == '\u00a0' })
        assertEquals(boxes.map { it.first + 1 }, boxes.map { it.second })
    }

    private fun ranges(editText: SimplenoteEditText, type: Class<*>): List<Pair<Int, Int>> {
        val text = editText.text!!
        return text.getSpans(0, text.length, type)
            .map { text.getSpanStart(it) to text.getSpanEnd(it) }
            .sortedBy { it.first }
    }

    /** The note editor's own layout, on screen and focused, wired the way NoteEditorFragment wires it. */
    private fun editor(content: String, wrap: (Context) -> Context = { it }): SimplenoteEditText {
        val controller = Robolectric.buildActivity(MenuActivity::class.java)
        activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val inflater = activity.layoutInflater.cloneInContext(wrap(activity))
        val scroll = inflater.inflate(R.layout.fragment_note_editor, null) as NestedScrollView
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

    class MenuActivity : Activity() {
        var isMenuOpen = false

        override fun onActionModeStarted(mode: ActionMode) {
            super.onActionModeStarted(mode)
            isMenuOpen = true
        }

        override fun onActionModeFinished(mode: ActionMode) {
            super.onActionModeFinished(mode)
            isMenuOpen = false
        }
    }

    private companion object {
        const val LIST = "- [ ] milk\n  - [x] eggs\nbread\n"
        const val WIDTH = 480
        const val HEIGHT = 640
    }
}
