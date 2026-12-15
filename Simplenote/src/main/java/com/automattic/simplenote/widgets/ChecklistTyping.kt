package com.automattic.simplenote.widgets

import android.text.Editable
import android.text.TextWatcher
import com.automattic.simplenote.utils.AutoBullet

/**
 * What the note editor does to its content after the user changes it: an auto-list after Enter and the conversion of a
 * typed markdown checklist.
 */
class ChecklistTyping(private val editor: SimplenoteEditText) {
    /** The cursor as of the last change or selection change, which AutoBullet compares with the new one. */
    var cursorPosition = 0

    /** Converts the checklists around a change, with [watcher] taken off so the conversion does not call it back. */
    fun onTextChanged(watcher: TextWatcher, start: Int, count: Int) {
        editor.removeTextChangedListener(watcher)
        editor.processChecklists(start, count)
        editor.addTextChangedListener(watcher)
    }

    fun afterTextChanged(editable: Editable) {
        val oldCursorPosition = cursorPosition
        cursorPosition = editor.selectionStart
        AutoBullet.apply(editable, oldCursorPosition, cursorPosition)
        cursorPosition = editor.selectionStart
    }
}
