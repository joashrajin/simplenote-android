package com.automattic.simplenote.widgets

import android.os.Build

/**
 * Follows TextView's undo history closely enough to tell which edits start an undo state: an undo returns the text to
 * how it read before the edit that started the state it takes back. It mirrors the merge decisions of the platform's
 * Editor.UndoInputFilter and EditOperation (read in android-all 16): an edit made by a text watcher, or later in the
 * same batch edit, always merges into the last one, an edit outside a batch edit never does, and otherwise typing
 * merges as EditOperation.mergeWith allows.
 *
 * Before Android 8.0 the filter was simpler: edits being composed were not recorded and only text watchers forced a
 * merge. [isLegacy] follows that much and no more, and freezes nothing for autocorrections or drops.
 *
 * Nothing depends on it being exact: [ChecklistUndoKeeper] goes by the text and only uses this to choose between
 * moments whose text reads the same.
 */
internal class UndoStateModel(private val isLegacy: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
    private class Operation(
        var type: Int,
        var start: Int,
        var oldLength: Int,
        var newLength: Int,
        val oldText: String?,
        var newText: String?,
        var isComposition: Boolean
    ) {
        var isFrozen = false
        val newTextEnd get() = start + newLength
        val oldTextEnd get() = start + oldLength
    }

    private var last: Operation? = null
    private var batchDepth = 0
    private var previousInSameBatch = false
    private var hasComposition = false
    private var isExpanding = false
    private var isDropping = false
    private var hasDropChanged = false

    /** Returns true for the outermost batch edit, which starts a user action. */
    fun beginBatchEdit(): Boolean {
        batchDepth++
        return batchDepth == 1
    }

    fun endBatchEdit() {
        if (batchDepth > 0) {
            batchDepth--
        }
        if (batchDepth == 0) {
            previousInSameBatch = false
        }
    }

    /** After an autocorrection the platform freezes the last edit, so the next one starts a state. */
    fun commitCorrection() {
        if (!isLegacy) {
            last?.isFrozen = true
        }
    }

    /**
     * Editor.onDrop freezes the last edit before and after the edits of a drop, but makes none, and freezes nothing,
     * for a drop inside the text being dragged. So the freeze before is made with the drop's first edit.
     */
    fun beginDrop() {
        isDropping = !isLegacy
        hasDropChanged = false
    }

    fun endDrop() {
        if (isDropping && hasDropChanged) {
            last?.isFrozen = true
        }
        isDropping = false
    }

    /** After an undo, a redo or setText, no edit can merge into what came before. */
    fun forget() {
        last = null
        previousInSameBatch = false
    }

    /**
     * Takes an edit that put [newText] at [start] in place of [oldText], in a text [lengthBefore] long. Returns null
     * when the platform would not record it, true when it starts an undo state and false when it merges into one.
     */
    fun record(
        start: Int,
        oldText: String,
        newText: String,
        lengthBefore: Int,
        isComposition: Boolean,
        isInTextWatcher: Boolean
    ): Boolean? {
        if (oldText.isEmpty() && newText.isEmpty()) {
            return null
        }
        if (isLegacy && isComposition) {
            return null
        }
        if (isDropping && !hasDropChanged) {
            hasDropChanged = true
            last?.isFrozen = true
        }

        val hadComposition = hasComposition
        hasComposition = isComposition
        val wasExpanding = isExpanding
        var separateState = false
        if (newText.length != oldText.length) {
            isExpanding = newText.length > oldText.length
            separateState = hadComposition && isExpanding != wasExpanding
        }
        if (hasComposition && newText == oldText) {
            return null
        }

        val isUserEdit = batchDepth > 0
        val edit = Operation(
            typeOf(oldText, newText),
            start,
            oldText.length,
            newText.length,
            oldText.short(),
            newText.short(),
            isComposition
        )
        val previous = last
        val startsState = when {
            previous == null -> true
            isInTextWatcher || (previousInSameBatch && !isLegacy) -> {
                if (!previous.mergeWith(edit)) {
                    // EditOperation.forceMergeWith: the two become a replacement of the whole text.
                    previous.type = REPLACE
                    previous.oldLength = lengthBefore - previous.newLength + previous.oldLength
                    previous.newLength = lengthBefore - oldText.length + newText.length
                    previous.start = 0
                    previous.newText = null
                    previous.isComposition = edit.isComposition
                }
                false
            }
            !isUserEdit -> true
            else -> separateState || !previous.mergeWith(edit)
        }
        if (startsState) {
            last = edit
        }
        previousInSameBatch = isUserEdit
        return startsState
    }

    private fun Operation.mergeWith(edit: Operation): Boolean = when {
        isFrozen -> false
        type == INSERT -> mergeInsertWith(edit)
        type == DELETE -> mergeDeleteWith(edit)
        else -> mergeReplaceWith(edit)
    }

    private fun Operation.mergeInsertWith(edit: Operation): Boolean = when {
        edit.type == INSERT && newTextEnd == edit.start -> {
            append(edit)
            isComposition = edit.isComposition
            true
        }
        isComposition && edit.type == REPLACE && start <= edit.start && newTextEnd >= edit.oldTextEnd -> {
            newText = null
            newLength += edit.newLength - edit.oldLength
            isComposition = edit.isComposition
            true
        }
        else -> false
    }

    private fun Operation.mergeDeleteWith(edit: Operation): Boolean {
        if (edit.type != DELETE || start != edit.oldTextEnd) {
            return false
        }
        start = edit.start
        oldLength += edit.oldLength
        isComposition = edit.isComposition
        return true
    }

    private fun Operation.mergeReplaceWith(edit: Operation): Boolean = when {
        edit.type == INSERT && newTextEnd == edit.start -> {
            append(edit)
            true
        }
        !isComposition -> false
        edit.type == DELETE && start <= edit.start && newTextEnd >= edit.oldTextEnd -> {
            newText = null
            newLength -= edit.oldLength
            if (newLength == 0) {
                type = DELETE
            }
            isComposition = edit.isComposition
            true
        }
        edit.type == REPLACE && start == edit.start && newText != null && newText == edit.oldText -> {
            newText = edit.newText
            newLength = edit.newLength
            isComposition = edit.isComposition
            true
        }
        else -> false
    }

    private fun Operation.append(edit: Operation) {
        newText = newText?.let { text -> edit.newText?.let { (text + it).short() } }
        newLength += edit.newLength
    }

    private fun String.short(): String? = if (length <= MAX_KEPT_TEXT) this else null

    private fun typeOf(oldText: String, newText: String) = when {
        oldText.isEmpty() -> INSERT
        newText.isEmpty() -> DELETE
        else -> REPLACE
    }

    companion object {
        private const val INSERT = 0
        private const val DELETE = 1
        private const val REPLACE = 2
        private const val MAX_KEPT_TEXT = 256
    }
}
