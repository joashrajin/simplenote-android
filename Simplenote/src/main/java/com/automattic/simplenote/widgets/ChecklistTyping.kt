package com.automattic.simplenote.widgets

import android.text.Editable
import android.text.TextWatcher
import com.automattic.simplenote.utils.AutoBullet

/**
 * What the note editor does to its content after the user changes it: an auto-list after Enter and the conversion of a
 * typed markdown checklist. Neither runs while an undo or redo changes the text. The undo history does not record what
 * text watchers change then, so it would fall out of step with the text, and what an undo puts back was converted
 * already.
 */
class ChecklistTyping(private val editor: SimplenoteEditText) {
    /** The cursor as of the last change or selection change, which AutoBullet compares with the new one. */
    var cursorPosition = 0

    /** Converts the checklists around a change, with [watcher] taken off so the conversion does not call it back. */
    fun onTextChanged(watcher: TextWatcher, start: Int, count: Int) {
        if (editor.isUndoingOrRedoing) {
            return
        }

        editor.removeTextChangedListener(watcher)
        editor.processChecklists(start, count)
        editor.addTextChangedListener(watcher)
    }

    fun afterTextChanged(editable: Editable) {
        if (editor.isUndoingOrRedoing) {
            cursorPosition = editor.selectionStart
            return
        }

        val oldCursorPosition = cursorPosition
        cursorPosition = editor.selectionStart
        AutoBullet.apply(editable, oldCursorPosition, cursorPosition)
        cursorPosition = editor.selectionStart
    }
}
