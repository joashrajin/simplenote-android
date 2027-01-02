package com.automattic.simplenote

import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NoteEditorTypingStateTest {
    @Test
    fun unchangedTextKeepsTheSelection() = assertSelection("one two three", 4 to 7)

    @Test
    fun textAddedOrRemovedBeforeMovesTheSelection() {
        assertSelection("zero one two three", 9 to 12)
        assertSelection("two three", 0 to 3)
    }

    @Test
    fun textAddedOrRemovedAfterLeavesTheSelection() {
        assertSelection("one two three four", 4 to 7)
        assertSelection("one two", 4 to 7)
    }

    @Test
    fun textAddedInsideTheSelectionIsSelectedToo() = assertSelection("one twenty-two three", 4 to 14)

    @Test
    fun textChangedOnBothSidesKeepsTheOffsetsInsideTheText() {
        assertSelection("ONE two THREE", 4 to 7)
        assertSelection("ONE", 3 to 3)
        assertSelection("", 0 to 0)
    }

    @Test
    fun theSavedStateHoldsNoTextOfTheNote() {
        val text = "one two three"
        val position = NoteEditorTypingState.Position(text, 4)
        val state = Bundle()

        NoteEditorTypingState("key", true, false, position, position).writeTo(state)

        @Suppress("DEPRECATION")
        val saved = state.keySet().map { state.get(it) }
        assertEquals(listOf("key"), saved.filterIsInstance<String>())
        assertEquals(emptyList<Any>(), saved.filterIsInstance<Array<*>>())
    }

    @Test
    fun aStateOfAnOlderVersionHasTheCursorAlone() {
        val state = Bundle().apply {
            putInt("state_cursor_position", 5)
            putBoolean("state_content_has_focus", true)
        }

        val typing = NoteEditorTypingState.from(state)!!

        assertEquals(true, typing.hasFocus)
        assertEquals(5 to 5, typing.selectionIn("one two three"))
        assertEquals(3 to 3, typing.selectionIn("one"))
    }

    @Test
    fun anOffsetBeforeTheTextIsMovedToItsStart() {
        val state = Bundle().apply {
            putInt("state_cursor_position", 0)
            putIntArray("state_selection_start", intArrayOf(-1, 3, 0, 1))
            putIntArray("state_selection_end", intArrayOf(-1, 3, 0, 1))
        }

        assertEquals(0 to 0, NoteEditorTypingState.from(state)!!.selectionIn("one"))
    }

    @Test
    fun aStateWithoutACursorIsNone() = assertNull(NoteEditorTypingState.from(Bundle()))

    private fun assertSelection(changedText: String, expected: Pair<Int, Int>) {
        val text = "one two three"
        val position = NoteEditorTypingState.Position(text, 4) to NoteEditorTypingState.Position(text, 7)
        val state = Bundle()
        NoteEditorTypingState("key", true, false, position.first, position.second).writeTo(state)

        assertEquals(expected, NoteEditorTypingState.from(state)!!.selectionIn(changedText))
    }
}
