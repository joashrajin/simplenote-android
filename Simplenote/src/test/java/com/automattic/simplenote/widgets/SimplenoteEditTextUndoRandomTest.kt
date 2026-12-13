package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * Random edits, undos and redos against the real platform undo, wired as NoteEditorFragment wires the editor. After
 * every undo or redo, the content that would be saved must be what it was at the moment TextView's history went back
 * or forward to. That moment is read from the platform itself: the sizes of its undo and redo stacks, by reflection,
 * say after each edit whether it started a state. After every edit, and every undo or redo that lands on such a moment,
 * each no-break space must also still be a box: the notes have no other, so a bare one is a lost marker.
 *
 * Before Android 8.0 TextView records no composed edit, yet applies its undo at offsets that composing has moved, so
 * after composing its undo can produce text the note never had. What boxes that should have is not known: such a
 * sequence ends there and is counted in the assertion message. Toggles are left out: they are no undo step, so the content they change cannot be read
 * off a stack of saved texts; SimplenoteEditTextUndoTest covers them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [23, 29, 35])
class SimplenoteEditTextUndoRandomTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))

    @Test
    fun everyUndoAndRedoGoesBackToTheSavedContentOfItsMoment() {
        val random = Random(SEED)
        var checked = 0
        var left = 0
        repeat(SEQUENCES) { sequence ->
            val undosAndRedos = runSequence(random, sequence)
            if (undosAndRedos < 0) left++ else checked += undosAndRedos
        }
        val summary = "undos and redos checked: $checked; sequences ended where the platform's text differed: $left"
        println("RANDOM $summary")
        assertTrue(summary, checked > SEQUENCES && left < SEQUENCES / 2)
    }

    /** Moment of the editor: its text and the content that would be saved. */
    private data class Moment(val text: String, val saved: String)

    private fun moment(editText: SimplenoteEditText) = Moment(editText.text.toString(), editText.plainTextContent)

    /** Returns how many undos and redos it checked, or -1 when the platform's own text left the sequence. */
    private fun runSequence(random: Random, sequence: Int): Int {
        val editText = editor(NOTES[random.nextInt(NOTES.size)])
        val undoable = ArrayList<Moment>()
        val redoable = ArrayList<Moment>()
        val steps = ArrayList<String>()
        var checked = 0

        repeat(STEPS) {
            val before = moment(editText)
            val undosBefore = undoCount(editText)
            when (val action = random.nextInt(12)) {
                0, 1, 2 -> {
                    val isUndo = action != 2
                    if ((if (isUndo) undosBefore else redoCount(editText)) == 0) {
                        return@repeat
                    }
                    steps.add(if (isUndo) "undo" else "redo")
                    editText.onTextContextMenuItem(if (isUndo) android.R.id.undo else android.R.id.redo)
                    val from = if (isUndo) undoable else redoable
                    val expected = from.removeAt(from.lastIndex)
                    (if (isUndo) redoable else undoable).add(before)
                    if (editText.text.toString() != expected.text) {
                        return -1
                    }
                    assertEveryBoxSpanned(editText, "sequence $sequence after ${steps.joinToString()}")
                    val description = "sequence $sequence after ${steps.joinToString()}"
                    assertEquals(description, expected.saved, editText.plainTextContent)
                    checked++
                }
                else -> {
                    steps.add(edit(editText, random, action))
                    assertEveryBoxSpanned(editText, "sequence $sequence after ${steps.joinToString()}")
                    val added = undoCount(editText) - undosBefore
                    if (added > 1) {
                        // Two states from one action: the moment between them was not seen.
                        return checked
                    }
                    if (added == 1) {
                        undoable.add(before)
                    }
                    if (redoCount(editText) == 0) {
                        redoable.clear()
                    }
                }
            }
        }
        return checked
    }

    /** Makes one random edit the way a keyboard, the clipboard or the toolbar would, and describes it. */
    private fun edit(editText: SimplenoteEditText, random: Random, action: Int): String {
        val text = editText.text!!
        val at = random.nextInt(text.length + 1)
        val connection = editText.onCreateInputConnection(EditorInfo())!!
        editText.setSelection(at)
        return when (action) {
            3 -> {
                val typed = WORDS[random.nextInt(WORDS.size)].take(1 + random.nextInt(3))
                typed.forEach { connection.commitText(it.toString(), 1) }
                "type '$typed' at $at"
            }
            4, 5 -> {
                connection.commitText("\n", 1)
                "enter at $at"
            }
            6 -> {
                val count = 1 + random.nextInt(3)
                repeat(count) { connection.deleteSurroundingText(1, 0) }
                "backspace $count at $at"
            }
            7 -> {
                val end = minOf(text.length, at + 1 + random.nextInt(8))
                text.delete(at, end)
                "delete $at..$end"
            }
            8 -> {
                val line = if (random.nextBoolean()) "- [ ] new\n" else "- [x] done\n"
                val lineStart = text.lastIndexOf('\n', at - 1) + 1
                editText.setSelection(lineStart)
                connection.commitText(line, 1)
                "paste '$line' at $lineStart"
            }
            9 -> {
                val end = minOf(text.length, at + random.nextInt(4))
                editText.setSelection(at, end)
                // Not the selected text itself: a box copied that way comes back bare, as on trunk.
                connection.commitText(if (random.nextBoolean()) "a" else "ab", 1)
                "replace $at..$end"
            }
            10 -> {
                // Only on a line without a box: taking a checklist away has crashes of its own in insertChecklist.
                val lineStart = text.lastIndexOf('\n', at - 1) + 1
                val lineEnd = text.indexOf('\n', at).let { if (it < 0) text.length else it }
                if ((lineStart until lineEnd).any { text[it] == '\u00a0' }) {
                    return "no checklist at $at"
                }
                editText.insertChecklist()
                "checklist at $at"
            }
            else -> {
                val word = WORDS[random.nextInt(WORDS.size)]
                for (length in 1..word.length) {
                    connection.setComposingText(word.take(length), 1)
                }
                connection.finishComposingText()
                "compose '$word' at $at"
            }
        }
    }

    private fun assertEveryBoxSpanned(editText: SimplenoteEditText, description: String) {
        val text = editText.text!!
        val spanned = text.getSpans(0, text.length, CheckableSpan::class.java).map { text.getSpanStart(it) }.sorted()
        assertEquals(description, text.indices.filter { text[it] == '\u00a0' }, spanned)
    }

    private fun undoCount(editText: TextView) = stackSize(editText, "mUndos")

    private fun redoCount(editText: TextView) = stackSize(editText, "mRedos")

    private fun stackSize(editText: TextView, field: String): Int {
        val editor = TextView::class.java.getDeclaredField("mEditor").apply { isAccessible = true }.get(editText)
        val undoManager = editor.javaClass.getDeclaredField("mUndoManager").apply { isAccessible = true }.get(editor)
        val stack = undoManager.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(undoManager)
        return (stack as List<*>).size
    }

    private fun editor(content: String): SimplenoteEditText {
        val editText = SimplenoteEditText(context)
        editText.setText(content)
        editText.processChecklistsOutsideUndoHistory()
        val typing = ChecklistTyping(editText)
        editText.addOnSelectionChangedListener { _, selEnd -> typing.cursorPosition = selEnd }
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) =
                typing.onTextChanged(this, start, count)

            override fun afterTextChanged(editable: Editable) = typing.afterTextChanged(editable)
        })
        return editText
    }

    companion object {
        private const val SEED = 381L
        private const val SEQUENCES = 150
        // TextView keeps 20 undo states; fewer edits than that keep the oldest one reachable.
        private const val STEPS = 24
        private val WORDS = listOf("milk", "eggs", "tea", "x")
        private val NOTES = listOf(
            "- [ ] milk\n- [x] eggs\n- [ ] tea",
            "Shopping\n- [x] milk\n  - [ ] eggs\n- [x] ",
            "- [x] a\n- [ ] a\n- [x] a",
            "plain\n- [ ] one"
        )
    }
}
