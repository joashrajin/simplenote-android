package com.automattic.simplenote

import android.os.Bundle
import com.automattic.simplenote.utils.contextAt
import com.automattic.simplenote.utils.findByContext

/**
 * Where the user is in a note's text, for the editor that replaces this one when the screen turns, folds or is split.
 * It holds only a few characters next to the selection, as the whole text can be too long for a saved state
 * (DODROID-884).
 */
internal class NoteEditorTypingState(
    val noteKey: String?,
    val hasFocus: Boolean,
    val isKeyboardDismissed: Boolean,
    private val start: Position,
    private val end: Position,
) {
    /** The selection's start and end in [text], which can have changed since. */
    fun selectionIn(text: String): Pair<Int, Int> = start.findIn(text) to end.findIn(text)

    /** Without a key it was saved before its note was shown, or by an older version of the app. */
    fun isFor(noteID: String?) = noteKey == null || noteKey == noteID

    fun writeTo(state: Bundle) {
        state.putString(STATE_CURSOR_NOTE_ID, noteKey)
        state.putInt(STATE_CURSOR_POSITION, start.offset)
        state.putIntArray(STATE_SELECTION_START, start.toIntArray())
        state.putIntArray(STATE_SELECTION_END, end.toIntArray())
        state.putStringArray(STATE_SELECTION_START_CONTEXT, start.context)
        state.putStringArray(STATE_SELECTION_END_CONTEXT, end.context)
        state.putBoolean(STATE_CONTENT_HAS_FOCUS, hasFocus)
        state.putBoolean(STATE_KEYBOARD_DISMISSED, isKeyboardDismissed)
    }

    /**
     * An offset with hashes of the text before and after it, which find it again after a change on one side, and the
     * text right next to it for a change on both.
     */
    class Position private constructor(private val values: IntArray, val context: Array<String>) {
        constructor(text: String, offset: Int) : this(
            intArrayOf(offset, text.length, text.hash(0, offset), text.hash(offset, text.length)),
            contextAt(text, offset).let { (before, after) -> arrayOf(before, after) },
        )

        val offset get() = values[0]

        fun toIntArray() = values

        // As NoteEditorFragment.newCursorLocation() does for a change that comes in while the note is open.
        fun findIn(text: String): Int {
            if (values.size < SIZE) {
                return offset.coerceIn(0, text.length)
            }

            val (_, length, hashBefore, hashAfter) = values
            val moved = offset + text.length - length
            return when {
                offset in 0..text.length && text.hash(0, offset) == hashBefore -> offset
                moved in 0..text.length && text.hash(moved, text.length) == hashAfter -> moved
                else -> findByContext(text, offset, context[0], context[1])
            }
        }

        companion object {
            private const val SIZE = 4

            // The app before this one saved the offset alone.
            fun from(values: IntArray?, context: Array<String>?, offset: Int) = Position(
                values?.takeIf { it.size == SIZE } ?: intArrayOf(offset),
                context?.takeIf { it.size == 2 } ?: arrayOf("", ""),
            )

            private fun String.hash(start: Int, end: Int): Int {
                var hash = 0
                for (i in start until end) hash = 31 * hash + this[i].code
                return hash
            }
        }
    }

    companion object {
        private const val STATE_CURSOR_NOTE_ID = "state_cursor_note_id"
        private const val STATE_CURSOR_POSITION = "state_cursor_position"
        private const val STATE_SELECTION_START = "state_selection_start"
        private const val STATE_SELECTION_END = "state_selection_end"
        private const val STATE_SELECTION_START_CONTEXT = "state_selection_start_context"
        private const val STATE_SELECTION_END_CONTEXT = "state_selection_end_context"
        private const val STATE_CONTENT_HAS_FOCUS = "state_content_has_focus"
        private const val STATE_KEYBOARD_DISMISSED = "state_keyboard_dismissed"

        fun from(state: Bundle): NoteEditorTypingState? {
            val cursor = state.getInt(STATE_CURSOR_POSITION, -1)
            if (cursor < 0) {
                return null
            }

            return NoteEditorTypingState(
                state.getString(STATE_CURSOR_NOTE_ID),
                state.getBoolean(STATE_CONTENT_HAS_FOCUS),
                state.getBoolean(STATE_KEYBOARD_DISMISSED),
                Position.from(
                    state.getIntArray(STATE_SELECTION_START),
                    state.getStringArray(STATE_SELECTION_START_CONTEXT),
                    cursor,
                ),
                Position.from(
                    state.getIntArray(STATE_SELECTION_END),
                    state.getStringArray(STATE_SELECTION_END_CONTEXT),
                    cursor,
                ),
            )
        }
    }
}
