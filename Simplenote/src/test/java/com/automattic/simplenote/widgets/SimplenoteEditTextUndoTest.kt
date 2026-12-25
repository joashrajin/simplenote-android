package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Drives the platform undo and redo of the note editor, wired as NoteEditorFragment wires it, and checks what would
 * be saved. TextView's undo history keeps plain strings and records a checklist conversion that follows Enter as a
 * replacement of the whole note, so without [ChecklistUndoKeeper] an undo leaves boxes as bare no-break spaces and the
 * note is saved without their markers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29, 35])
class SimplenoteEditTextUndoTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))

    @Test
    fun undoAndRedoOfEnterAtTheEndOfAChecklistKeepEveryMarker() {
        val editText = editor("- [ ] milk\n- [x] eggs")
        type(editText, "\n", at = editText.length())
        assertEquals("- [ ] milk\n- [x] eggs\n- [ ] ", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [ ] milk\n- [x] eggs")

        redo(editText)
        assertSaved(editText, "- [ ] milk\n- [x] eggs\n- [ ] ")
    }

    @Test
    fun undoAndRedoOfEnterInTheMiddleOfALineKeepEveryMarker() {
        val editText = editor("- [ ] milk\n- [ ] eggs\n- [ ] tea")
        type(editText, "\n", at = 11)
        assertEquals("- [ ] milk\n- [ ] eg\n- [ ] gs\n- [ ] tea", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [ ] milk\n- [ ] eggs\n- [ ] tea")

        redo(editText)
        assertSaved(editText, "- [ ] milk\n- [ ] eg\n- [ ] gs\n- [ ] tea")
    }

    @Test
    fun undoingASplitOfTheOnlyLineKeepsItsCheckedMarker() {
        val editText = editor("- [x] ab")
        type(editText, "\n", at = 3)
        assertEquals("- [x] a\n- [ ] b", editText.plainTextContent)

        undo(editText)

        assertSaved(editText, "- [x] ab")
    }

    @Test
    fun undoAndRedoOfTypingThenEnterKeepTheMarker() {
        val editText = editor("- [ ] milk")
        type(editText, "s\n", at = editText.length())
        assertEquals("- [ ] milks\n- [ ] ", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [ ] milk")

        redo(editText)
        assertSaved(editText, "- [ ] milks\n- [ ] ")
    }

    @Test
    fun undoingBackspacesThroughABoxPutsItBack() {
        val editText = editor("- [x] eggs")
        editText.setSelection(2)
        backspace(editText, times = 2)
        assertEquals("eggs", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [x] eggs")

        redo(editText)
        assertSaved(editText, "eggs")
    }

    @Test
    fun undoingBackspaceKeysHeldThroughSeveralItemsPutsEveryOneBack() {
        val editText = editor("Shopping\n- [ ] milk\n- [x] eggs\n- [ ] tea")
        val length = editText.length()
        editText.setSelection(length)
        repeat(length - 9) {
            editText.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            editText.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }
        assertEquals("Shopping\n", editText.plainTextContent)

        // Each key is an undo step of its own.
        repeat(length - 9) {
            undo(editText)
            assertEveryBoxSpanned(editText)
        }

        assertSaved(editText, "Shopping\n- [ ] milk\n- [x] eggs\n- [ ] tea")
    }

    @Test
    fun undoingEnterOnAnEmptyItemPutsTheItemBack() {
        val editText = editor("- [x] milk\n- [x] ")
        type(editText, "\n", at = editText.length())
        assertEquals("- [x] milk\n", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [x] milk\n- [x] ")

        redo(editText)
        assertSaved(editText, "- [x] milk\n")
    }

    @Test
    fun undoingEnterRightAfterABoxPutsTheBoxBack() {
        val editText = editor("- [x] ab")
        type(editText, "\n", at = 2)
        assertEquals("ab", editText.plainTextContent)

        undo(editText)

        assertSaved(editText, "- [x] ab")
    }

    @Test
    fun undoingAPasteAboveALineLikeItKeepsEachState() {
        val editText = editor("- [x] a")
        paste(editText, "- [ ] a\n", at = 0)
        assertEquals("- [ ] a\n- [x] a", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [x] a")

        redo(editText)
        assertSaved(editText, "- [ ] a\n- [x] a")
    }

    @Test
    fun undoingTypingOnACheckedEmptyItemKeepsItChecked() {
        val editText = editor("- [ ] milk\n- [x] ")
        type(editText, "eggs\n", at = editText.length())
        assertEquals("- [ ] milk\n- [x] eggs\n- [ ] ", editText.plainTextContent)

        undo(editText)

        assertSaved(editText, "- [ ] milk\n- [x] ")
    }

    @Test
    fun undoAndRedoAfterTogglingACheckboxKeepTheToggle() {
        val editText = editor("- [ ] milk\n- [x] eggs")
        type(editText, "\n", at = editText.length())
        toggle(editText, 0)
        assertEquals("- [x] milk\n- [x] eggs\n- [ ] ", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [x] milk\n- [x] eggs")

        redo(editText)
        assertSaved(editText, "- [x] milk\n- [x] eggs\n- [ ] ")
    }

    @Test
    fun aBoxToggledAfterAnEarlierUndoComesBackInItsNewState() {
        val editText = editor("- [ ] eggs\nmilk")
        editText.text!!.delete(0, 7)
        undo(editText)
        toggle(editText, 0)
        editText.setSelection(2)
        backspace(editText, times = 2)
        assertEquals("eggs\nmilk", editText.plainTextContent)

        undo(editText)

        assertSaved(editText, "- [x] eggs\nmilk")
    }

    @Test
    fun undoingTheRemovalOfACheckedLineBringsItBackChecked() {
        val editText = editor("milk\n- [x] eggs\n- [ ] tea")
        editText.text!!.delete(5, 12)
        assertEquals("milk\n- [ ] tea", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "milk\n- [x] eggs\n- [ ] tea")

        redo(editText)
        assertSaved(editText, "milk\n- [ ] tea")
    }

    @Test
    fun undoingTheRemovalOfALineLikeTheNextOneGivesEachItsOwnState() {
        val editText = editor("- [ ] milk\n- [x] milk")
        editText.text!!.delete(0, 7)

        undo(editText)

        assertSaved(editText, "- [ ] milk\n- [x] milk")
    }

    @Test
    fun aNoBreakSpaceThatWasNotABoxStaysTextThroughUndoAndRedo() {
        val editText = editor("- [x] eggs\n  b")
        type(editText, "\n", at = 6)

        undo(editText)
        assertSaved(editText, "- [x] eggs\n  b")

        redo(editText)
        assertSaved(editText, "- [x] eggs\n- [ ] \n  b")
    }

    @Test
    fun undoingACutPastTheSameTextPastedBackBringsTheBoxBack() {
        val editText = editor("milk\n- [x] eggs")
        editText.text!!.delete(4, 11)
        // A box pasted back arrives as a bare no-break space: the clipboard keeps no CheckableSpan.
        paste(editText, "\n\u00a0 eggs", at = 4)
        assertEquals("milk\n\u00a0 eggs", editText.plainTextContent)
        type(editText, "!", at = 0)

        undo(editText)
        assertSaved(editText, "milk\n\u00a0 eggs")
        undo(editText)
        assertSaved(editText, "milk")
        // The text reads as it did after the paste too, but the undo goes back to before the cut.
        undo(editText)
        assertSaved(editText, "milk\n- [x] eggs")
    }

    @Test
    fun undoAndRedoThroughSeveralStepsGoBackAndForthExactly() {
        val editText = editor("- [ ] milk\n- [x] eggs")
        val saved = mutableListOf(editText.plainTextContent)
        type(editText, "\n", at = editText.length())
        saved.add(editText.plainTextContent)
        type(editText, "!", at = 6)
        saved.add(editText.plainTextContent)
        editText.text!!.delete(0, 8)
        toggle(editText, 0)
        saved.add(editText.plainTextContent)
        type(editText, "\n", at = 6)
        saved.add(editText.plainTextContent)
        assertEquals(
            listOf(
                "- [ ] milk\n- [x] eggs",
                "- [ ] milk\n- [x] eggs\n- [ ] ",
                "- [ ] milk!\n- [x] eggs\n- [ ] ",
                "- [ ] eggs\n- [ ] ",
                "- [ ] eggs\n- [ ] \n- [ ] "
            ),
            saved
        )

        // A toggle is not an undo step, so the states before it come back with eggs unchecked too.
        val withEggsUnchecked = { index: Int -> saved[index].replace("- [x] eggs", "- [ ] eggs") }
        for (index in saved.lastIndex - 1 downTo 0) {
            undo(editText)
            assertSaved(editText, withEggsUnchecked(index))
        }
        for (index in 1..saved.lastIndex) {
            redo(editText)
            assertSaved(editText, withEggsUnchecked(index))
        }
    }

    @Test
    fun undoAfterANewEditFollowingAnUndoKeepsEveryMarker() {
        val editText = editor("- [ ] milk\n- [x] eggs")
        type(editText, "\n", at = editText.length())
        undo(editText)
        type(editText, "\n", at = 6)
        assertEquals("- [ ] milk\n- [ ] \n- [x] eggs", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [ ] milk\n- [x] eggs")

        redo(editText)
        assertSaved(editText, "- [ ] milk\n- [ ] \n- [x] eggs")
    }

    @Test
    fun undoingComposedTextThenEnterKeepsEveryMarker() {
        val editText = editor("- [x] milk\n- [ ] ")
        editText.setSelection(editText.length())
        val connection = connection(editText)
        for (word in listOf("e", "eg", "egg", "eggs")) {
            connection.setComposingText(word, 1)
        }
        connection.finishComposingText()
        connection.commitText("\n", 1)
        assertEquals("- [x] milk\n- [ ] eggs\n- [ ] ", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [x] milk\n- [ ] ")

        redo(editText)
        assertSaved(editText, "- [x] milk\n- [ ] eggs\n- [ ] ")
    }

    @Test
    fun undoAndRedoOfEnterOnAnIndentedItemKeepEveryMarker() {
        val editText = editor("- [x] milk\n  - [x] eggs")
        type(editText, "\n", at = editText.length())
        assertEquals("- [x] milk\n  - [x] eggs\n  - [ ] ", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [x] milk\n  - [x] eggs")

        redo(editText)
        assertSaved(editText, "- [x] milk\n  - [x] eggs\n  - [ ] ")
    }

    @Test
    fun undoAndRedoOfAToolbarChecklistKeepEveryMarker() {
        val editText = editor("- [x] eggs\nmilk")
        editText.setSelection(editText.length())
        editText.insertChecklist()
        assertEquals("- [x] eggs\n- [ ] milk", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [x] eggs\nmilk")

        redo(editText)
        assertSaved(editText, "- [x] eggs\n- [ ] milk")
    }

    @Test
    fun undoingTheToolbarTakingAChecklistAwayBringsItBackChecked() {
        val editText = editor("- [ ] eggs\n- [x] milk")
        editText.setSelection(editText.length())
        editText.insertChecklist()
        assertEquals("- [ ] eggs\nmilk", editText.plainTextContent)

        undo(editText)
        assertSaved(editText, "- [ ] eggs\n- [x] milk")

        redo(editText)
        assertSaved(editText, "- [ ] eggs\nmilk")
    }

    @Test
    fun undoAndRedoRightAfterOpeningANoteChangeNothing() {
        val editText = editor("- [ ] milk\n- [x] eggs")

        editText.onTextContextMenuItem(android.R.id.undo)
        assertEquals("\u00a0 milk\n\u00a0 eggs", editText.text.toString())
        assertSaved(editText, "- [ ] milk\n- [x] eggs")

        editText.onTextContextMenuItem(android.R.id.redo)
        assertEquals("\u00a0 milk\n\u00a0 eggs", editText.text.toString())
        assertSaved(editText, "- [ ] milk\n- [x] eggs")
    }

    @Test
    fun aNoteUpdatedWhileOpenIsNotUndoneToMarkdown() {
        val editText = editor("milk")
        // A remote update, or a version picked in the history sheet, sets the text with the watcher attached.
        editText.setText("- [ ] milk\n- [x] eggs")
        editText.processChecklistsOutsideUndoHistory()

        editText.onTextContextMenuItem(android.R.id.undo)

        assertEquals("\u00a0 milk\n\u00a0 eggs", editText.text.toString())
        assertSaved(editText, "- [ ] milk\n- [x] eggs")
    }

    @Test
    fun undoingAPasteOfTheSameTextOverItBringsTheBoxesBack() {
        val editText = editor("- [x] a\n- [ ] b")
        // Copied and pasted back over the selection: the clipboard keeps no CheckableSpan.
        editText.setSelection(0, editText.length())
        connection(editText).commitText(editText.text.toString(), 1)
        assertEquals("\u00a0 a\n\u00a0 b", editText.plainTextContent)

        undo(editText)

        assertSaved(editText, "- [x] a\n- [ ] b")
    }

    @Test
    fun undoingAPasteThatReadsTheSameButIsCheckedOtherwiseBringsTheOldStatesBack() {
        val editText = editor("- [x] a\n- [ ] b")
        editText.setSelection(0, editText.length())
        connection(editText).commitText("- [ ] a\n- [x] b", 1)
        assertEquals("- [ ] a\n- [x] b", editText.plainTextContent)

        undo(editText)

        assertSaved(editText, "- [x] a\n- [ ] b")
    }

    @Test
    fun undoingEditsThatMergedIntoAPasteOfTheSameTextGoesBackToBeforeThePaste() {
        val editText = editor("- [ ] milk")
        editText.setSelection(0, editText.length())
        connection(editText).commitText("- [ ] milk", 1)
        toggle(editText, 0)
        type(editText, "\n", at = editText.length())
        type(editText, "\n", at = editText.length())
        assertEquals("- [x] milk\n", editText.plainTextContent)

        undo(editText)

        assertSaved(editText, "- [ ] milk")
    }

    @Test
    fun undoingAChecklistPastedOverANoBreakSpaceLeavesItText() {
        val editText = editor("\u00a0 milk")
        editText.setSelection(0, editText.length())
        connection(editText).commitText("- [ ] milk", 1)
        assertEquals("- [ ] milk", editText.plainTextContent)

        undo(editText)

        assertSaved(editText, "\u00a0 milk")
    }

    @Test
    fun typingOverASelectedBoxSavesWhatWasTypedAndUndoingItBringsTheBoxBack() {
        val editText = editor("- [x] milk")
        editText.setSelection(0, 1)
        connection(editText).commitText("a", 1)
        assertSaved(editText, "a milk")

        undo(editText)

        assertSaved(editText, "- [x] milk")
    }

    @Test
    fun aComposedWordPutBackUnchangedLeavesTheRedoInPlace() {
        val editText = editor("- [ ] milk\n- [x] eggs")
        type(editText, "\n", at = editText.length())
        undo(editText)
        // A keyboard composes a word again and leaves it as it was: TextView records nothing and keeps its redo.
        val connection = connection(editText)
        connection.setComposingRegion(9, 13)
        connection.setComposingText("eggs", 1)
        connection.finishComposingText()

        redo(editText)

        assertSaved(editText, "- [ ] milk\n- [x] eggs\n- [ ] ")
    }

    @Test
    fun tenUndosOfEnterOnALongChecklistPutEveryBoxBack() {
        val content = longChecklist(lines = 2_000)
        val editText = editor(content)
        assertTrue(editText.length() > 120_000)
        // From the bottom up, so that each Enter is its own undo state at a line end that has not moved.
        for (line in 1_900 downTo 100 step 200) {
            type(editText, "\n", at = lineEnd(editText, line))
        }

        repeat(10) { undo(editText) }

        assertSaved(editText, content)
    }

    @Test
    fun manyUndosAndRedosOfOneEnterOnALongChecklistKeepEveryBox() {
        val content = longChecklist(lines = 1_000)
        val editText = editor(content)
        type(editText, "\n", at = editText.length())
        val entered = editText.plainTextContent

        repeat(20) { press ->
            if (press % 2 == 0) undo(editText) else redo(editText)
            assertEquals(if (press % 2 == 0) content else entered, editText.plainTextContent)
        }
    }

    @Test
    fun anUndoPastTheEndOfTheLogKeepsTheBoxesOnTheTextItLeftAsItWas() {
        val editText = editor("- [x] milk\n- [ ] eggs")
        type(editText, "\n", at = editText.length())
        // Typing at the end merges into the Enter's undo state, and pushes its start out of the keeper's log.
        val connection = connection(editText)
        repeat(10_050) { connection.commitText("z", 1) }

        undo(editText)

        assertSaved(editText, "- [x] milk\n- [ ] eggs")
    }

    @Test
    @Config(sdk = [23])
    fun beforeAndroid8UndoingABoxDeletedBeforeAComposedWordComesBackAsABox() {
        val editText = editor("- [ ] milk")
        editText.setSelection(1)
        backspace(editText, times = 1)
        val connection = connection(editText)
        // Android 7.1 and older record no composed edit, so the undo takes back the box's deletion alone.
        connection.setComposingText("e", 1)
        connection.finishComposingText()
        backspace(editText, times = 1)
        assertEquals(" milk", editText.plainTextContent)

        undo(editText)

        assertSaved(editText, "- [ ] milk")
    }

    @Test
    @Config(sdk = [23])
    fun beforeAndroid8UndoingABoxDeletedUnderAComposedLetterBringsTheBoxBack() {
        val editText = editor("- [x] milk")
        editText.setSelection(1)
        backspace(editText, times = 1)
        val connection = connection(editText)
        // Unrecorded, so the undo puts the box back next to the letter: a text the note never had.
        connection.setComposingText("e", 1)
        connection.finishComposingText()

        undo(editText)

        assertSaved(editText, "- [x]e milk")
    }

    @Test
    fun aRedoWithNothingToRedoLeavesTheNextKeysInTheSameUndoState() {
        val editText = editor("Shopping\n- [ ] milk")
        editText.setSelection(editText.length())
        backspace(editText, times = 4)
        assertTrue(connection(editText).performContextMenuAction(android.R.id.redo))
        backspace(editText, times = 2)
        assertEquals("Shopping\n", editText.plainTextContent)

        undo(editText)

        assertSaved(editText, "Shopping\n- [ ] milk")
    }

    @Test
    fun aKeyTypedAfterAnAutocorrectionIsAnUndoStateOfItsOwn() {
        val editText = editor("- [ ] milk\n- [x] eggs")
        type(editText, "\n", at = editText.length())
        editText.onCommitCorrection(CorrectionInfo(0, "milk", "milk"))
        type(editText, "a", at = editText.length())

        undo(editText)
        assertSaved(editText, "- [ ] milk\n- [x] eggs\n- [ ] ")
        undo(editText)
        assertSaved(editText, "- [ ] milk\n- [x] eggs")
    }

    @Test
    fun aRedoKeepsEveryBoxAfterEditsTextViewDidNotRecordFilledTheLog() {
        val paragraph = "word ".repeat(20_000)
        val editText = editor("- [x] milk\n- [ ] eggs\n$paragraph")
        type(editText, "\n", at = 10)
        val entered = editText.plainTextContent
        undo(editText)
        // A keyboard composing the paragraph again unchanged: TextView records nothing and keeps its redo, while the
        // keeper logs every character, well past its cap.
        val connection = connection(editText)
        val start = editText.text!!.indexOf("word")
        repeat(12) {
            connection.setComposingRegion(start, editText.length())
            connection.setComposingText(paragraph, 1)
            connection.finishComposingText()
        }

        redo(editText)

        assertSaved(editText, entered)
    }

    @Test
    fun controlZKeepsEveryMarker() {
        val editText = editor("- [ ] milk\n- [x] eggs")
        type(editText, "\n", at = editText.length())

        val controlZ = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON)
        assertTrue(editText.onKeyShortcut(KeyEvent.KEYCODE_Z, controlZ))

        assertSaved(editText, "- [ ] milk\n- [x] eggs")
    }

    @Test
    fun keyboardUndoCommandKeepsEveryMarker() {
        val editText = editor("- [ ] milk\n- [x] eggs")
        type(editText, "\n", at = editText.length())

        assertTrue(connection(editText).performContextMenuAction(android.R.id.undo))

        assertSaved(editText, "- [ ] milk\n- [x] eggs")
    }

    @Test
    fun canUndoAndCanRedoTrackTypingUndoRedoAndReset() {
        val editText = editor("- [ ] milk")
        val transitions = mutableListOf<Pair<Boolean, Boolean>>()
        editText.setOnUndoRedoStateChangedListener { canUndo, canRedo ->
            transitions.add(canUndo to canRedo)
        }

        assertFalse(editText.canUndo)
        assertFalse(editText.canRedo)

        type(editText, "s", at = editText.length())
        assertTrue(editText.canUndo)
        assertFalse(editText.canRedo)
        assertEquals(listOf(true to false), transitions)

        // Additional merged keystrokes do not emit redundant state transitions.
        type(editText, "hake", at = editText.length())
        assertTrue(editText.canUndo)
        assertFalse(editText.canRedo)
        assertEquals(listOf(true to false), transitions)

        undo(editText)
        assertFalse(editText.canUndo)
        assertTrue(editText.canRedo)
        assertSaved(editText, "- [ ] milk")
        assertEquals(listOf(true to false, false to true), transitions)

        redo(editText)
        assertTrue(editText.canUndo)
        assertFalse(editText.canRedo)
        assertSaved(editText, "- [ ] milkshake")
        assertEquals(listOf(true to false, false to true, true to false), transitions)

        // Typing after an undo clears redo availability.
        undo(editText)
        assertTrue(editText.canRedo)
        type(editText, "!", at = editText.length())
        assertTrue(editText.canUndo)
        assertFalse(editText.canRedo)

        // Loading a new note via setText resets both flags.
        editText.setText("New note")
        assertFalse(editText.canUndo)
        assertFalse(editText.canRedo)
    }

    @Test
    fun insertChecklistUpdatesUndoRedoAvailabilityAndPreservesCheckboxes() {
        val editText = editor("milk")
        assertFalse(editText.canUndo)
        assertFalse(editText.canRedo)

        editText.setSelection(editText.length())
        editText.insertChecklist()
        assertTrue(editText.canUndo)
        assertFalse(editText.canRedo)
        assertSaved(editText, "- [ ] milk")

        undo(editText)
        assertFalse(editText.canUndo)
        assertTrue(editText.canRedo)
        assertSaved(editText, "milk")

        redo(editText)
        assertTrue(editText.canUndo)
        assertFalse(editText.canRedo)
        assertSaved(editText, "- [ ] milk")
    }

    /** [lines] checklist lines of 65 characters in the editor, every third one checked. */
    private fun longChecklist(lines: Int) = (0 until lines).joinToString("\n") { index ->
        val marker = if (index % 3 == 0) "- [x]" else "- [ ]"
        "$marker item ${index.toString().padStart(4, '0')} with enough words to fill up the whole line nicely"
    }

    private fun lineEnd(editText: SimplenoteEditText, line: Int): Int {
        val text = editText.text!!
        var end = -1
        repeat(line + 1) { end = text.indexOf('\n', end + 1) }
        return end
    }

    private fun undo(editText: SimplenoteEditText) {
        assertTrue(editText.onTextContextMenuItem(android.R.id.undo))
    }

    private fun redo(editText: SimplenoteEditText) {
        assertTrue(editText.onTextContextMenuItem(android.R.id.redo))
    }

    private fun connection(editText: SimplenoteEditText): InputConnection =
        editText.onCreateInputConnection(EditorInfo())!!

    /** Types [text] at [at] one character at a time, as a keyboard commits it. */
    private fun type(editText: SimplenoteEditText, text: String, at: Int) {
        editText.setSelection(at)
        val connection = connection(editText)
        for (character in text) {
            connection.commitText(character.toString(), 1)
        }
    }

    private fun backspace(editText: SimplenoteEditText, times: Int) {
        val connection = connection(editText)
        repeat(times) {
            connection.deleteSurroundingText(1, 0)
        }
    }

    /** Pastes [text] at [at] from the keyboard's clipboard, which commits it as plain text. */
    private fun paste(editText: SimplenoteEditText, text: String, at: Int) {
        editText.setSelection(at)
        connection(editText).commitText(text, 1)
    }

    private fun assertEveryBoxSpanned(editText: SimplenoteEditText) {
        val text = editText.text!!
        val spanned = text.getSpans(0, text.length, CheckableSpan::class.java).map { text.getSpanStart(it) }.sorted()
        assertEquals(text.indices.filter { text[it] == '\u00a0' }, spanned)
    }

    private fun toggle(editText: SimplenoteEditText, offset: Int) {
        val text = editText.text!!
        text.getSpans(offset, offset + 1, CheckableSpan::class.java).single().onClick(editText)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Checks the content that would be saved, and that every box has its icon once the icon window is updated. */
    private fun assertSaved(editText: SimplenoteEditText, expected: String) {
        assertEquals(expected, editText.plainTextContent)
        shadowOf(Looper.getMainLooper()).idle()
        val text = editText.text!!
        val boxes = text.getSpans(0, text.length, CheckableSpan::class.java).map { text.getSpanStart(it) }.sorted()
        val icons = text.getSpans(0, text.length, CenteredImageSpan::class.java).map { text.getSpanStart(it) }.sorted()
        assertEquals(boxes, icons)
    }

    /**
     * Wires the editor the way NoteEditorFragment does: the note is set and converted with no watcher, then a watcher
     * hands every change to [ChecklistTyping], as the fragment's does. The fragment's watcher also saves, clears search
     * matches and styles the title, none of which changes the text.
     */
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
}
