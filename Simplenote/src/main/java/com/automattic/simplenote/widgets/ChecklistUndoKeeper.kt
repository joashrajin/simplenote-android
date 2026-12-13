package com.automattic.simplenote.widgets

import android.text.Editable
import android.text.Spannable
import android.text.Spanned
import android.text.TextWatcher
import com.automattic.simplenote.utils.ChecklistUtils.CHAR_NO_BREAK_SPACE

/**
 * Puts back the checkboxes that the platform undo and redo strip. TextView's undo history keeps plain strings, so
 * whatever an undo or redo inserts comes back as bare no-break spaces, and a box without its [CheckableSpan] is saved
 * without its marker. An edit made by a text watcher that cannot merge with the edit before it, such as a checklist
 * conversion after Enter, is even recorded as a replacement of the whole note, so one undo strips every box.
 *
 * An undo or redo only ever takes the text back to how it read at an earlier moment. This keeps a log of every change
 * to the text, with the characters and the [CheckableSpan]s each one removed, and finds that moment: for an undo, the
 * last one before it, following the history the way TextView does, at which the text read as it does now; for a redo,
 * the moment before the undo it takes back. The boxes of that moment are put back with the very [CheckableSpan]s they
 * had, so each keeps its current state, toggles included, and a no-break space that was not a box then stays text.
 *
 * Logging a change costs a copy of the characters it removes and, only when it removes some, a look-up of the spans
 * over them. Finding the moment reads the whole text and runs only for an undo or redo.
 */
internal class ChecklistUndoKeeper : TextWatcher {
    private class Change(val start: Int, val removedText: String, val insertedLength: Int) {
        /** Boxes this change removed, at their offsets in the text before it. */
        var removedBoxes: List<Pair<CheckableSpan, Int>> = emptyList()

        /** Boxes put back after an undo or redo, which changes no text. */
        var restoredBoxes: List<CheckableSpan> = emptyList()
    }

    /**
     * An undo or redo: the changes logged from [start] up to [end] took the text back to how it read at [landsAt], or
     * to a moment that could not be found when that is -1. Moments are counts of logged changes.
     */
    private class Jump(val start: Long, val end: Long, val landsAt: Long)

    private class Pending(val change: Change, val candidates: List<Pair<CheckableSpan, Int>>)

    private val changes = ArrayDeque<Change>()
    private val pending = ArrayDeque<Pending>()
    private val jumpsByEnd = HashMap<Long, Jump>()
    private val redoable = ArrayList<Jump>()
    private var firstMoment = 0L
    private var loggedChars = 0L
    private var undoStart = -1L

    private val now get() = firstMoment + changes.size

    override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
        if (undoStart < 0) {
            // Like TextView, a new edit leaves nothing to redo.
            redoable.clear()
        }

        val change = Change(start, if (count > 0) s.subSequence(start, start + count).toString() else "", after)
        log(change)

        val candidates = if (count > 0 && s is Spanned) {
            s.getSpans(start, start + count, CheckableSpan::class.java)
                .map { it to s.getSpanStart(it) }
                .filter { (_, offset) -> offset in start until start + count }
        } else {
            emptyList()
        }
        pending.addLast(Pending(change, candidates))
    }

    override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
        val done = pending.removeLastOrNull() ?: return
        if (done.candidates.isNotEmpty() && s is Spanned) {
            done.change.removedBoxes = done.candidates.filter { (span, _) -> s.getSpanStart(span) < 0 }
        }
    }

    override fun afterTextChanged(s: Editable) = Unit

    /** Forgets every change: TextView forgets its undo history when its text is set, so none can be returned to. */
    fun reset() {
        firstMoment = now
        changes.clear()
        pending.clear()
        jumpsByEnd.clear()
        redoable.clear()
        loggedChars = 0
    }

    fun beforeUndoOrRedo() {
        undoStart = now
    }

    /**
     * Gives the boxes that the undo or redo since [beforeUndoOrRedo] left without a [CheckableSpan] their spans back,
     * and returns how many it put back.
     */
    fun afterUndoOrRedo(isRedo: Boolean, text: Editable): Int {
        val start = undoStart
        undoStart = -1
        if (start < 0 || now == start) {
            return 0
        }

        val undoneByRedo = if (isRedo) redoable.removeLastOrNull() else null
        val found = findMoment(text.toString(), start, undoneByRedo)
        val restored = found?.second.orEmpty().toList().filter { (span, offset) ->
            text.getSpanStart(span) < 0 &&
                offset < text.length &&
                text[offset] == CHAR_NO_BREAK_SPACE &&
                text.getSpans(offset, offset + 1, CheckableSpan::class.java).none { text.getSpanStart(it) == offset }
        }
        for ((span, offset) in restored) {
            text.setSpan(span, offset, offset + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (restored.isNotEmpty()) {
            log(Change(0, "", 0).also { change -> change.restoredBoxes = restored.map { it.first } })
        }

        val jump = Jump(start, now, found?.first ?: -1)
        jumpsByEnd[jump.end] = jump
        if (!isRedo) {
            redoable.add(jump)
        }
        return restored.size
    }

    /**
     * Walks the log back from now to the moment the undo or redo that started at [start] took the text back to, and
     * returns that moment with the boxes it had that are gone since, at their offsets then. For a redo that is the
     * moment before [undoneByRedo]. Earlier undos and redos are followed as TextView does: the moment before one is
     * the moment before the one it landed on.
     */
    private fun findMoment(current: String, start: Long, undoneByRedo: Jump?): Pair<Long, Map<CheckableSpan, Int>>? {
        val text = TextBehind(current)
        val boxes = HashMap<CheckableSpan, Int>()
        var moment = now
        while (true) {
            if (moment <= start) {
                if (undoneByRedo == null && text.readsAsCurrent()) {
                    return moment to boxes
                }
                if (moment == undoneByRedo?.start) {
                    return if (text.readsAsCurrent()) moment to boxes else null
                }
                val jump = jumpsByEnd[moment]
                if (jump != null && jump !== undoneByRedo && jump.landsAt >= 0) {
                    moment = jump.landsAt
                    continue
                }
            }
            if (moment <= firstMoment || (undoneByRedo != null && moment < undoneByRedo.start)) {
                return null
            }

            val change = changes[(moment - 1 - firstMoment).toInt()]
            if (!text.undo(change.start, change.insertedLength, change.removedText)) {
                return null
            }
            undoBoxes(boxes, change)
            moment--
        }
    }

    private fun undoBoxes(boxes: MutableMap<CheckableSpan, Int>, change: Change) {
        val insertedEnd = change.start + change.insertedLength
        val shift = change.removedText.length - change.insertedLength
        val iterator = boxes.entries.iterator()
        while (iterator.hasNext()) {
            val box = iterator.next()
            when {
                box.value >= insertedEnd -> box.setValue(box.value + shift)
                box.value >= change.start -> iterator.remove()
            }
        }
        for ((span, offset) in change.removedBoxes) {
            boxes[span] = offset
        }
        for (span in change.restoredBoxes) {
            boxes.remove(span)
        }
    }

    private fun log(change: Change) {
        changes.addLast(change)
        loggedChars += change.removedText.length
        while (changes.size > 1 && (changes.size > MAX_CHANGES || loggedChars > MAX_LOGGED_CHARS)) {
            loggedChars -= changes.removeFirst().removedText.length
            firstMoment++
        }
        if (jumpsByEnd.isNotEmpty() && jumpsByEnd.values.any { it.start < firstMoment }) {
            jumpsByEnd.values.removeAll { it.start < firstMoment }
            redoable.removeAll { it.start < firstMoment }
        }
    }

    /**
     * An earlier text, kept as the part of [current] it starts with, a middle of its own and the part of [current] it
     * ends with, so that undoing a change costs about as much as the change.
     */
    private class TextBehind(private val current: String) {
        private var prefix = current.length
        private val middle = StringBuilder()
        private var suffix = 0

        private val length get() = prefix + middle.length + suffix

        /** Undoes a change that put [insertedLength] characters at [start] in place of [removedText]. */
        fun undo(start: Int, insertedLength: Int, removedText: String): Boolean {
            val end = start + insertedLength
            if (start < 0 || end > length) {
                return false
            }
            if (start < prefix) {
                middle.insert(0, current, start, prefix)
                prefix = start
            }
            val middleEnd = prefix + middle.length
            if (end > middleEnd) {
                val from = current.length - suffix
                middle.append(current, from, from + end - middleEnd)
                suffix -= end - middleEnd
            }
            middle.replace(start - prefix, end - prefix, removedText)
            trim()
            return true
        }

        fun readsAsCurrent() = middle.isEmpty() && prefix + suffix == current.length

        private fun trim() {
            var head = 0
            while (head < middle.length && prefix + head < current.length - suffix &&
                middle[head] == current[prefix + head]
            ) {
                head++
            }
            prefix += head
            middle.delete(0, head)

            var tail = 0
            while (tail < middle.length && current.length - suffix - 1 - tail >= prefix &&
                middle[middle.length - 1 - tail] == current[current.length - suffix - 1 - tail]
            ) {
                tail++
            }
            suffix += tail
            middle.setLength(middle.length - tail)
        }
    }

    companion object {
        // TextView keeps 20 undo states; these bound the log on a long session, well past what those reach.
        private const val MAX_CHANGES = 10_000
        private const val MAX_LOGGED_CHARS = 1_000_000L
    }
}
