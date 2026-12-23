package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.text.Editable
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
        val editorKeystroke = medianNanos(editorSampling) {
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

    @Test
    fun undosAfterManyOthersOnALongerChecklistStayQuickAndKeepTypingCheap() {
        val editText = longChecklist(lines = 2_000)
        val connection = editText.onCreateInputConnection(EditorInfo())!!
        // Ten Enters, each an undo state of its own as it is at a different line end, from the bottom up.
        for (line in 1_900 downTo 100 step 200) {
            editText.setSelection(lineEnd(editText, line))
            connection.commitText("\n", 1)
        }

        val undos = LongArray(10) {
            val start = System.nanoTime()
            assertTrue(editText.onTextContextMenuItem(android.R.id.undo))
            System.nanoTime() - start
        }
        val text = editText.text!!
        val middle = text.length / 2
        val keystroke = medianNanos(editorSampling) {
            text.insert(middle, "a")
            text.delete(middle, middle + 1)
        } / 2
        println(
            "BENCHMARK ten undos of Enter on ${text.length} chars and 2000 boxes: " +
                "first ${undos.first() / 1_000}us, tenth ${undos.last() / 1_000}us; " +
                "a keystroke after them, keeper included, ${keystroke}ns"
        )

        assertEquals(2_000, text.getSpans(0, text.length, CheckableSpan::class.java).size)
    }

    /** Counts instead of times, so that it holds on any machine: what each keystroke asks of the note's spans. */
    @Test
    fun aKeystrokeAwayFromTheBoxesLooksUpSpansOnlyForWhatItRemoves() {
        val text = CountingEditable(longChecklist().text!!)
        val keeper = ChecklistUndoKeeper()
        val middle = text.indexOf("enough", text.length / 2)
        val box = text.indexOf('\u00a0', middle)

        val insert = text.countsOf { keeper.typed(text, middle, removed = 0, inserted = 1) }
        val composing = text.countsOf { keeper.typed(text, middle, removed = 4, inserted = 5) }
        val backspace = text.countsOf { keeper.typed(text, middle, removed = 1, inserted = 0) }
        val backspaceOnBox = text.countsOf { keeper.typed(text, box, removed = 1, inserted = 0) }
        println("BENCHMARK keeper span calls per keystroke on ${text.length} chars and $BOXES boxes: insert $insert, " +
            "composing replace $composing, backspace $backspace, backspace over a box $backspaceOnBox")

        assertEquals(SpanCalls(lookUps = 0, found = 0, changes = 0), insert)
        assertEquals(SpanCalls(lookUps = 1, found = 0, changes = 0), composing)
        assertEquals(SpanCalls(lookUps = 1, found = 0, changes = 0), backspace)
    }

    private data class SpanCalls(val lookUps: Int, val found: Int, val changes: Int)

    private class CountingEditable(private val text: Editable) : Editable by text {
        private var lookUps = 0
        private var found = 0
        private var changes = 0

        override fun <T : Any?> getSpans(start: Int, end: Int, type: Class<T>?): Array<T> {
            lookUps++
            return text.getSpans(start, end, type).also { found += it.size }
        }

        override fun setSpan(what: Any?, start: Int, end: Int, flags: Int) {
            changes++
            text.setSpan(what, start, end, flags)
        }

        override fun removeSpan(what: Any?) {
            changes++
            text.removeSpan(what)
        }

        override fun toString() = text.toString()

        fun countsOf(block: () -> Unit): SpanCalls {
            lookUps = 0
            found = 0
            changes = 0
            block()
            return SpanCalls(lookUps, found, changes)
        }
    }

    private fun ChecklistUndoKeeper.typed(text: CharSequence, at: Int, removed: Int, inserted: Int) {
        beforeTextChanged(text, at, removed, inserted)
        onTextChanged(text, at, removed, inserted)
    }

    private class Sampling(val warmUp: Int, val rounds: Int, val batch: Int)

    /**
     * Median of rounds of calls, per call. The log fills up and trims itself along the way. A keystroke in the editor
     * costs up to a millisecond on these notes, so it gets far fewer calls than the keeper alone, unless
     * -Dsimplenote.fullBenchmark=true asks for the same sampling: CI runs the unit tests twice.
     */
    private fun medianNanos(sampling: Sampling = KEEPER_SAMPLING, block: () -> Unit): Long {
        repeat(sampling.warmUp) { block() }
        val rounds = LongArray(sampling.rounds) {
            val start = System.nanoTime()
            repeat(sampling.batch) { block() }
            (System.nanoTime() - start) / sampling.batch
        }
        rounds.sort()
        return rounds[sampling.rounds / 2]
    }

    private val editorSampling =
        if (System.getProperty("simplenote.fullBenchmark").toBoolean()) KEEPER_SAMPLING else EDITOR_SAMPLING

    private fun lineEnd(editText: SimplenoteEditText, line: Int): Int {
        val text = editText.text!!
        var end = -1
        repeat(line + 1) { end = text.indexOf('\n', end + 1) }
        return end
    }

    /** [lines] checklist lines of about 50 characters, every fourth one checked, with the editor's conversion. */
    private fun longChecklist(lines: Int = BOXES): SimplenoteEditText {
        val content = (0 until lines).joinToString("\n") { index ->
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
        private val KEEPER_SAMPLING = Sampling(warmUp = 20_000, rounds = 21, batch = 2_000)
        private val EDITOR_SAMPLING = Sampling(warmUp = 200, rounds = 11, batch = 20)
        private const val MAX_KEYSTROKE_NANOS = 50_000L
    }
}
