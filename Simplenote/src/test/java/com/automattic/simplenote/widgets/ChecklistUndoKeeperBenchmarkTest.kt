package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins what [ChecklistUndoKeeper] adds to a keystroke on a long checklist: the icon window exists to keep typing in
 * such a note fast. Times are JVM times under Robolectric and printed for the record; the bounds are loose so that a
 * slow machine does not fail them, and only catch the log doing work in proportion to the note.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ChecklistUndoKeeperBenchmarkTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))

    @Test
    fun loggingAKeystrokeCostsTheSameWhateverTheLengthOfTheNote() {
        val editText = longChecklist()
        val text = editText.text!!
        val keeper = ChecklistUndoKeeper()
        val middle = text.length / 2
        val box = text.indexOf(' ', middle)

        val insert = medianNanos { keeper.typed(text, middle, removed = 0, inserted = 1) }
        val composing = medianNanos { keeper.typed(text, middle, removed = 4, inserted = 5) }
        val backspaceOnBox = medianNanos { keeper.typed(text, box, removed = 1, inserted = 0) }
        val editorKeystroke = medianNanos {
            text.insert(middle, "a")
            text.delete(middle, middle + 1)
        } / 2
        println("BENCHMARK keeper per keystroke on ${text.length} chars and $BOXES boxes: insert ${insert}ns, " +
            "composing replace ${composing}ns, backspace over a box ${backspaceOnBox}ns; " +
            "a whole keystroke in the editor, keeper included, ${editorKeystroke}ns")

        assertTrue(insert < MAX_KEYSTROKE_NANOS)
        assertTrue(composing < MAX_KEYSTROKE_NANOS)
        assertTrue(backspaceOnBox < MAX_KEYSTROKE_NANOS)
    }

    @Test
    fun undoingAWholeNoteReplacementOnALongChecklistPutsEveryBoxBack() {
        val editText = longChecklist()
        val connection = editText.onCreateInputConnection(EditorInfo())!!
        editText.setSelection(editText.length())
        connection.commitText("\n", 1)

        val start = System.nanoTime()
        assertTrue(editText.onTextContextMenuItem(android.R.id.undo))
        val undo = System.nanoTime() - start
        println("BENCHMARK whole-note undo on ${editText.length()} chars and $BOXES boxes: ${undo / 1_000}us")

        val text = editText.text!!
        assertEquals(BOXES, text.getSpans(0, text.length, CheckableSpan::class.java).size)
    }

    private fun ChecklistUndoKeeper.typed(text: CharSequence, at: Int, removed: Int, inserted: Int) {
        beforeTextChanged(text, at, removed, inserted)
        onTextChanged(text, at, removed, inserted)
    }

    /** Median of [ROUNDS] rounds of [BATCH] calls, per call. The log fills up and trims itself along the way. */
    private fun medianNanos(block: () -> Unit): Long {
        repeat(WARM_UP) { block() }
        val rounds = LongArray(ROUNDS) {
            val start = System.nanoTime()
            repeat(BATCH) { block() }
            (System.nanoTime() - start) / BATCH
        }
        rounds.sort()
        return rounds[ROUNDS / 2]
    }

    /** About 50,000 characters in [BOXES] checklist lines, every fourth one checked, with the editor's conversion. */
    private fun longChecklist(): SimplenoteEditText {
        val content = (0 until BOXES).joinToString("\n") { index ->
            val marker = if (index % 4 == 0) "- [x]" else "- [ ]"
            "$marker item ${index.toString().padStart(4, '0')} with enough words to fill up a line ok"
        }
        val editText = SimplenoteEditText(context)
        editText.setText(content)
        editText.processChecklistsOutsideUndoHistory()
        return editText
    }

    companion object {
        private const val BOXES = 1_000
        private const val WARM_UP = 20_000
        private const val ROUNDS = 21
        private const val BATCH = 2_000
        private const val MAX_KEYSTROKE_NANOS = 50_000L
    }
}
