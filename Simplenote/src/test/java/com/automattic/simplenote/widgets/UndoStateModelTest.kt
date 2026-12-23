package com.automattic.simplenote.widgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which edits [UndoStateModel] has start an undo state, as Editor.UndoInputFilter decides. */
class UndoStateModelTest {
    @Test
    fun typingInOneBatchAfterAnotherMergesUntilTheEditIsFrozen() {
        val model = UndoStateModel(isLegacy = false)

        assertEquals(true, model.typed(0, "a", length = 0))
        assertEquals(false, model.typed(1, "b", length = 1))
        model.commitCorrection()
        assertEquals(true, model.typed(2, "c", length = 2))
    }

    @Test
    fun aDropStartsAStateAndTheEditAfterItStartsAnother() {
        val model = UndoStateModel(isLegacy = false)
        model.typed(0, "a", length = 0)

        model.beginDrop()
        val dropped = model.record(1, "", "b", 1, isComposition = false, isInTextWatcher = false)
        model.endDrop()

        assertEquals(true, dropped)
        assertEquals(true, model.typed(2, "c", length = 2))
    }

    @Test
    fun aDropThatChangesNothingFreezesNothing() {
        val model = UndoStateModel(isLegacy = false)
        model.typed(0, "a", length = 0)

        model.beginDrop()
        model.endDrop()

        assertEquals(false, model.typed(1, "b", length = 1))
    }

    @Test
    fun aWatcherEditMergesIntoTheEditItFollows() {
        val model = UndoStateModel(isLegacy = false)

        assertEquals(true, model.typed(0, "\n", length = 0))
        assertEquals(false, model.record(0, "- [ ]", " ", 6, isComposition = false, isInTextWatcher = true))
    }

    @Test
    fun beforeAndroid8ComposedTextIsNotRecordedAndAutocorrectionFreezesNothing() {
        val model = UndoStateModel(isLegacy = true)
        model.typed(0, "a", length = 0)

        assertNull(model.record(1, "", "e", 1, isComposition = true, isInTextWatcher = false))
        model.commitCorrection()
        assertEquals(false, model.typed(1, "b", length = 1))
    }

    @Test
    fun beforeAndroid8LaterEditsOfABatchDoNotForceAMerge() {
        val model = UndoStateModel(isLegacy = true)
        model.beginBatchEdit()
        model.record(0, "", "a", 0, isComposition = false, isInTextWatcher = false)

        // Not adjacent, so it would merge only when forced.
        assertEquals(true, model.record(5, "x", "", 6, isComposition = false, isInTextWatcher = false))
        model.endBatchEdit()
    }

    /** One key typed at [start] in its own batch edit, as a keyboard commits it. */
    private fun UndoStateModel.typed(start: Int, text: String, length: Int): Boolean? {
        beginBatchEdit()
        val startsState = record(start, "", text, length, isComposition = false, isInTextWatcher = false)
        endBatchEdit()
        return startsState
    }
}
