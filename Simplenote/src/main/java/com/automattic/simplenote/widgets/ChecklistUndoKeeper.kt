package com.automattic.simplenote.widgets

import android.text.Editable
import android.text.NoCopySpan
import android.text.Spannable
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.view.inputmethod.BaseInputConnection
import com.automattic.simplenote.utils.ChecklistUtils.CHAR_NO_BREAK_SPACE

/**
 * Puts back the checkboxes that the platform undo and redo strip. TextView's undo history keeps plain strings, so
 * whatever an undo or redo inserts comes back as bare no-break spaces, and a box without its [CheckableSpan] is saved
 * without its marker. An edit made by a text watcher that cannot merge with the edit before it, such as a checklist
 * conversion after Enter, is even recorded as a replacement of the whole note, so one undo strips every box.
 *
 * An undo or redo only ever takes the text back to how it read at an earlier moment. This keeps a log of every change
 * to the text, with the characters and the [CheckableSpan]s each one removed, and finds that moment. For an undo it is
 * the start of the undo state taken back: the latest moment, at least one edit back and following earlier undos and
 * redos the way TextView does, at which the text read as it does now, preferring the one [UndoStateModel] marks as
 * the start of a state. For a redo it is the moment before the undo it takes back. The boxes of that moment get the
 * very [CheckableSpan]s they had back, so each keeps its current state, toggles included, and a no-break space that
 * was not a box then stays text. Should no moment be found, the boxes the undo or redo itself removed are put back
 * where it left the text as it was.
 *
 * It is set on the text by [attachTo] as two spans: one that hears of a change before any other watcher, so that it
 * reads the change before they make edits of their own, and one that hears of it after all of them, so that an edit
 * made in between is known to come from a watcher. Logging a change costs a copy of the characters it removes and,
 * only when it removes some, a look-up of the spans over them. Finding the moment runs only for an undo
 * or redo. Once one has landed, the characters its own changes removed are dropped: walks back step over it.
 */
internal class ChecklistUndoKeeper : TextWatcher, NoCopySpan {
    fun interface OnUndoRedoStateChangedListener {
        fun onUndoRedoStateChanged(canUndo: Boolean, canRedo: Boolean)
    }

    private class Change(val start: Int, var removedText: String?, val insertedLength: Int, val isUndoOrRedo: Boolean) {
        val removedLength = removedText?.length ?: 0

        /** Boxes this change removed, at their offsets in the text before it. */
        var removedBoxes: List<Pair<CheckableSpan, Int>> = emptyList()

        /** Boxes whose span stayed on the no-break space that replaced theirs, at their offsets before it. */
        var keptBoxes: List<Pair<CheckableSpan, Int>> = emptyList()

        /** Boxes put back after an undo or redo, which changes no text. */
        var restoredBoxes: List<CheckableSpan> = emptyList()

        /** Whether [UndoStateModel] has this change start an undo state, so the moment before it can be landed on. */
        var startsState = false
    }

    /**
     * An undo or redo: the changes logged from [start] up to [end] took the text back to how it read at [landsAt], or
     * to a moment that could not be found when that is -1. Moments are counts of logged changes.
     */
    private class Jump(val start: Long, val end: Long, val landsAt: Long)

    private class Pending(
        val change: Change,
        val candidates: List<Pair<CheckableSpan, Int>>,
        val lengthBefore: Int,
        val isInTextWatcher: Boolean,
        val isRecorded: Boolean
    ) {
        var newText: String? = null
        var isComposition = false
    }

    private val changes = ArrayDeque<Change>()
    private val pending = ArrayDeque<Pending>()
    private val unmodelled = ArrayDeque<Pending>()
    private val jumpsByEnd = HashMap<Long, Jump>()
    private val redoable = ArrayList<Jump>()
    private val model = UndoStateModel()
    private val iconsToRemove = ArrayList<CenteredImageSpan>()
    private val iconsToShrink = ArrayList<CenteredImageSpan>()
    private var firstMoment = 0L
    private var oldestJumpStart = Long.MAX_VALUE
    private var loggedChars = 0L
    private var undoStart = -1L
    private var depth = 0
    private var isRecording = true
    private var undoCount = 0
    private var redoCount = 0
    private var lastNotifiedCanUndo = false
    private var lastNotifiedCanRedo = false
    private var onUndoRedoStateChangedListener: OnUndoRedoStateChangedListener? = null

    val canUndo: Boolean
        get() = undoCount > 0

    val canRedo: Boolean
        get() = redoCount > 0

    private val now get() = firstMoment + changes.size

    fun setOnUndoRedoStateChangedListener(listener: OnUndoRedoStateChangedListener?) {
        onUndoRedoStateChangedListener = listener
        lastNotifiedCanUndo = canUndo
        lastNotifiedCanRedo = canRedo
    }

    private fun notifyUndoRedoStateChanged() {
        val currentCanUndo = canUndo
        val currentCanRedo = canRedo
        if (currentCanUndo != lastNotifiedCanUndo || currentCanRedo != lastNotifiedCanRedo) {
            lastNotifiedCanUndo = currentCanUndo
            lastNotifiedCanRedo = currentCanRedo
            onUndoRedoStateChangedListener?.onUndoRedoStateChanged(currentCanUndo, currentCanRedo)
        }
    }

    override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
        val removedText = if (count > 0) TextUtils.substring(s, start, start + count) else ""
        val change = Change(start, removedText, after, undoStart >= 0)
        log(change, s.length)

        val candidates = if (count > 0 && s is Spanned) {
            s.getSpans(start, start + count, CheckableSpan::class.java)
                .map { it to s.getSpanStart(it) }
                .filter { (_, offset) -> offset in start until start + count }
        } else {
            emptyList()
        }
        val next = Pending(change, candidates, s.length, depth > 0, isRecording && undoStart < 0)
        pending.addLast(next)
        if (next.isRecorded) {
            unmodelled.addLast(next)
        }
        depth++
    }

    override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
        val done = pending.removeLastOrNull() ?: return
        if (done.candidates.isNotEmpty() && s is Spannable) {
            sortCandidates(s, done, start, count)
        }
        if (done.isRecorded) {
            done.newText = TextUtils.substring(s, start, start + count)
            // Like the platform, which reads it off the text being put in: is all of that being composed?
            done.isComposition = count > 0 && s is Spannable &&
                BaseInputConnection.getComposingSpanStart(s) in 0..start &&
                BaseInputConnection.getComposingSpanEnd(s) >= start + count
            modelInOrder()
        }
    }

    override fun afterTextChanged(s: Editable) = Unit

    private val afterEveryWatcher = object : TextWatcher, NoCopySpan {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit

        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit

        override fun afterTextChanged(s: Editable) {
            if (depth > 0) {
                depth--
            }
            // Icons change once every watcher, DynamicLayout's among them, has heard of the change.
            if (iconsToRemove.isNotEmpty()) {
                iconsToRemove.forEach { s.removeSpan(it) }
                iconsToRemove.clear()
            }
            if (iconsToShrink.isNotEmpty()) {
                iconsToShrink.forEach { shrinkToBox(s, it) }
                iconsToShrink.clear()
            }
        }
    }

    /** Sets the keeper on [text], which needs doing again for each new text TextView is given. */
    fun attachTo(text: Spannable) {
        if (text.getSpanStart(this) < 0) {
            val first = Spanned.SPAN_INCLUSIVE_INCLUSIVE or (FIRST_PRIORITY shl Spanned.SPAN_PRIORITY_SHIFT)
            text.setSpan(this, 0, text.length, first)
            text.setSpan(afterEveryWatcher, 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
    }

    /** Forgets every change: TextView forgets its undo history when its text is set, so none can be returned to. */
    fun reset() {
        firstMoment = now
        changes.clear()
        pending.clear()
        unmodelled.clear()
        jumpsByEnd.clear()
        redoable.clear()
        loggedChars = 0
        oldestJumpStart = Long.MAX_VALUE
        undoCount = 0
        redoCount = 0
        settle()
        model.forget()
        notifyUndoRedoStateChanged()
    }

    /**
     * A user action starts here, outside any change. Should a watcher have thrown while hearing of an earlier change,
     * the watchers after it never heard the end of that change: forget what was waiting on it.
     */
    private fun settle() {
        depth = 0
        pending.clear()
        unmodelled.clear()
    }

    fun beginBatchEdit() {
        if (model.beginBatchEdit()) {
            settle()
        }
    }

    fun endBatchEdit() = model.endBatchEdit()

    /** TextView froze its last edit after an autocorrection. */
    fun commitCorrection() = model.commitCorrection()

    fun beginDrop() = model.beginDrop()

    fun endDrop() = model.endDrop()

    /** Changes made while this is false are kept out of TextView's undo history. */
    fun setRecording(isRecording: Boolean) {
        this.isRecording = isRecording
    }

    fun beforeUndoOrRedo() {
        settle()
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
            // Nothing was undone or redone, and TextView's history is as it was.
            if (start >= 0 && now == start) {
                if (isRedo) {
                    redoCount = 0
                } else {
                    undoCount = 0
                }
                notifyUndoRedoStateChanged()
            }
            return 0
        }
        model.forget()

        val undoneByRedo = if (isRedo) redoable.removeLastOrNull() else null
        val found = findMoment(text.toString(), start, isRedo, undoneByRedo)
        undoneByRedo?.let { freeBoxes(it) }
        val restored = found.boxes.toList().filter { (span, offset) ->
            text.getSpanStart(span) < 0 &&
                offset in 0 until text.length &&
                text[offset] == CHAR_NO_BREAK_SPACE &&
                text.getSpans(offset, offset + 1, CheckableSpan::class.java).none { text.getSpanStart(it) == offset }
        }
        for ((span, offset) in restored) {
            text.setSpan(span, offset, offset + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (restored.isNotEmpty()) {
            val change = Change(0, "", 0, true)
            log(change, text.length)
            setBoxes(change, restored = restored.map { it.first })
        }

        val jump = Jump(start, now, found.moment)
        jumpsByEnd[jump.end] = jump
        oldestJumpStart = minOf(oldestJumpStart, jump.start)
        if (jump.landsAt >= 0) {
            dropRemovedText(jump)
        }
        if (!isRedo) {
            redoable.add(jump)
            undoCount = (undoCount - 1).coerceAtLeast(0)
            redoCount = (redoCount + 1).coerceAtMost(MAX_UNDO_STATES)
        } else {
            // A later redo takes back an undo, never a redo: walks only ever step over this one.
            freeBoxes(jump)
            undoCount = (undoCount + 1).coerceAtMost(MAX_UNDO_STATES)
            redoCount = (redoCount - 1).coerceAtLeast(0)
        }
        notifyUndoRedoStateChanged()
        return restored.size
    }

    private class Found(val moment: Long, val boxes: Map<CheckableSpan, Int>)

    /**
     * Walks the log back from now to the moment the undo or redo that started at [start] took the text back to, and
     * returns it with the boxes it had that are gone since, at their offsets in the current text. Earlier undos and
     * redos are followed as TextView does: the moment before one is the moment before the one it landed on.
     */
    private fun findMoment(current: String, start: Long, isRedo: Boolean, undoneByRedo: Jump?): Found {
        val text = TextBehind(current)
        val boxes = HashMap<CheckableSpan, Int>()
        var moment = now
        while (moment > start) {
            val change = changeBefore(moment)
            if (!text.undo(change.start, change.insertedLength, change.removedText)) {
                return Found(-1, emptyMap())
            }
            undoBoxes(boxes, change)
            moment--
        }
        val unchanged = text.unchangedOffsets(boxes)

        val found = when {
            undoneByRedo != null -> boxesBefore(undoneByRedo, moment, boxes)
            isRedo -> latestMomentReadingAsCurrent(moment, text, boxes)
            else -> undoLanding(moment, text, boxes)
        }
        return found ?: Found(-1, unchanged + boxesOfTheDeletionPutBack(current, start))
    }

    /**
     * When no moment reads as now, as when TextView recorded an edit the log cannot place, and the undo or redo put
     * back exactly what the latest deletion at that offset removed: that deletion's boxes, where they were.
     */
    private fun boxesOfTheDeletionPutBack(current: String, start: Long): Map<CheckableSpan, Int> {
        val own = (maxOf(start, firstMoment) until now).map { changeAt(it) }.filter { it.restoredBoxes.isEmpty() }
        val insertion = own.singleOrNull() ?: return emptyMap()
        val end = insertion.start + insertion.insertedLength
        if (insertion.removedLength != 0 || insertion.insertedLength == 0 || end > current.length) {
            return emptyMap()
        }
        val inserted = current.substring(insertion.start, end)
        for (moment in maxOf(start, firstMoment) - 1 downTo firstMoment) {
            val change = changeAt(moment)
            if (change.isUndoOrRedo || change.removedLength == 0) {
                continue
            }
            return if (change.start == insertion.start && change.removedText == inserted) {
                change.removedBoxes.toMap()
            } else {
                emptyMap()
            }
        }
        return emptyMap()
    }

    /** For a redo: the boxes at the moment before [undone], which is where the redo lands. Text is not needed. */
    private fun boxesBefore(undone: Jump, from: Long, boxes: HashMap<CheckableSpan, Int>): Found? {
        var moment = from
        while (moment > undone.start) {
            val jump = jumpsByEnd[moment]
            if (jump != null && jump !== undone && jump.landsAt >= 0) {
                moment = jump.landsAt
                continue
            }
            if (moment <= firstMoment) {
                return null
            }
            undoBoxes(boxes, changeBefore(moment))
            moment--
        }
        return if (moment == undone.start) Found(moment, boxes) else null
    }

    /** For a redo with no undo to take back: the latest moment at which the text read as it does now. */
    private fun latestMomentReadingAsCurrent(from: Long, text: TextBehind, boxes: HashMap<CheckableSpan, Int>): Found? {
        var moment = from
        while (!text.readsAsCurrent()) {
            if (moment <= firstMoment) {
                return null
            }
            val change = changeBefore(moment)
            if (!text.undo(change.start, change.insertedLength, change.removedText)) {
                return null
            }
            undoBoxes(boxes, change)
            moment--
        }
        return Found(moment, boxes)
    }

    /**
     * For an undo: the start of the state it took back. That is at least one edit back, and its text reads as now: the
     * text decides. [UndoStateModel] only breaks ties between moments that read the same. The first moment it marks as
     * the start of a state is taken when it reads as now. Where it does not, the model is out of step with TextView,
     * and the latest moment that reads as now is taken, walking on as far as the log goes if none has yet.
     */
    private fun undoLanding(from: Long, text: TextBehind, boxes: HashMap<CheckableSpan, Int>): Found? {
        var moment = from
        var pastAnEdit = false
        var latestReadingAsCurrent: Found? = null
        var isModelInStep = true
        while (true) {
            if (pastAnEdit) {
                val readsAsCurrent = text.readsAsCurrent()
                if (readsAsCurrent && !isModelInStep) {
                    return Found(moment, boxes)
                }
                if (readsAsCurrent && latestReadingAsCurrent == null) {
                    latestReadingAsCurrent = Found(moment, HashMap(boxes))
                }
                if (isModelInStep && moment < now && moment >= firstMoment && changeAt(moment).startsState) {
                    if (readsAsCurrent) {
                        return Found(moment, boxes)
                    }
                    if (latestReadingAsCurrent != null) {
                        return latestReadingAsCurrent
                    }
                    isModelInStep = false
                }
            }
            val jump = jumpsByEnd[moment]
            if (jump != null && jump.landsAt >= 0) {
                moment = jump.landsAt
                pastAnEdit = false
                continue
            }
            if (moment <= firstMoment) {
                return latestReadingAsCurrent
            }
            val change = changeBefore(moment)
            if (!text.undo(change.start, change.insertedLength, change.removedText)) {
                return latestReadingAsCurrent
            }
            undoBoxes(boxes, change)
            if (!change.isUndoOrRedo) {
                pastAnEdit = true
            }
            moment--
        }
    }

    private fun changeBefore(moment: Long) = changes[(moment - 1 - firstMoment).toInt()]

    private fun changeAt(moment: Long) = changes[(moment - firstMoment).toInt()]

    private fun undoBoxes(boxes: MutableMap<CheckableSpan, Int>, change: Change) {
        val insertedEnd = change.start + change.insertedLength
        val shift = change.removedLength - change.insertedLength
        val kept = change.keptBoxes.toMap()
        val iterator = boxes.entries.iterator()
        while (iterator.hasNext()) {
            val box = iterator.next()
            val keptAt = kept[box.key]
            when {
                keptAt != null -> box.setValue(keptAt)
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

    /**
     * Splits the boxes a change replaced into the ones it removed and the ones whose span stayed on what replaced
     * them. A span left on anything but a no-break space, such as a selected box typed over, is taken off with its
     * icon, as if the box had been deleted: it would otherwise be saved as a marker in place of what was typed. One
     * that stays, as when a copied checklist line is pasted over a selected box, is stretched by the platform over all
     * of what replaced the box, and is cut back to the box with its icon for the same reason.
     */
    private fun sortCandidates(text: Spannable, done: Pending, start: Int, count: Int) {
        val removed = ArrayList<Pair<CheckableSpan, Int>>()
        val kept = ArrayList<Pair<CheckableSpan, Int>>()
        for ((span, offset) in done.candidates) {
            val now = text.getSpanStart(span)
            when {
                now < 0 -> removed.add(span to offset)
                now in start until start + count && text[now] != CHAR_NO_BREAK_SPACE -> {
                    text.removeSpan(span)
                    iconsToRemove.addAll(text.getSpans(now, now + 1, CenteredImageSpan::class.java))
                    removed.add(span to offset)
                }
                now in start until start + count -> {
                    if (text.getSpanEnd(span) > now + 1) {
                        shrinkToBox(text, span)
                        iconsToShrink.addAll(text.getSpans(now, now + 1, CenteredImageSpan::class.java))
                    }
                    kept.add(span to offset)
                }
            }
        }
        setBoxes(done.change, removed, kept)
    }

    /** Leaves [span] on its first character only, or alone if it is gone. */
    private fun shrinkToBox(text: Spannable, span: Any) {
        val start = text.getSpanStart(span)
        if (start >= 0 && text.getSpanEnd(span) > start + 1) {
            text.setSpan(span, start, start + 1, text.getSpanFlags(span))
        }
    }

    private fun setBoxes(
        change: Change,
        removed: List<Pair<CheckableSpan, Int>> = emptyList(),
        kept: List<Pair<CheckableSpan, Int>> = emptyList(),
        restored: List<CheckableSpan> = emptyList()
    ) {
        change.removedBoxes = removed
        change.keptBoxes = kept
        change.restoredBoxes = restored
        loggedChars += boxCost(change)
    }

    /** The boxes an undo or redo logged are needed only while a redo can take it back. */
    private fun freeBoxes(jump: Jump) {
        if (jump.landsAt < 0) {
            return
        }
        for (moment in maxOf(jump.start, firstMoment) until minOf(jump.end, now)) {
            val change = changeAt(moment)
            loggedChars -= boxCost(change)
            change.removedBoxes = emptyList()
            change.keptBoxes = emptyList()
            change.restoredBoxes = emptyList()
        }
    }

    private fun boxCost(change: Change) =
        CHARS_PER_BOX * (change.removedBoxes.size + change.keptBoxes.size + change.restoredBoxes.size)

    /** Hands changes to the model in the order they were made, each once what it inserted is known. */
    private fun modelInOrder() {
        var recorded = false
        while (unmodelled.isNotEmpty() && unmodelled.first().newText != null) {
            val next = unmodelled.removeFirst()
            val startsState = model.record(
                next.change.start,
                next.change.removedText.orEmpty(),
                next.newText!!,
                next.lengthBefore,
                next.isComposition,
                next.isInTextWatcher
            ) ?: continue
            next.change.startsState = startsState
            if (startsState) {
                undoCount = (undoCount + 1).coerceAtMost(MAX_UNDO_STATES)
            }
            // Like TextView, a recorded edit leaves nothing to redo.
            redoable.forEach { freeBoxes(it) }
            redoable.clear()
            redoCount = 0
            recorded = true
        }
        if (recorded) {
            notifyUndoRedoStateChanged()
        }
    }

    private fun dropRemovedText(jump: Jump) {
        for (moment in maxOf(jump.start, firstMoment) until minOf(jump.end, now)) {
            val change = changeAt(moment)
            loggedChars -= change.removedText?.length ?: 0
            change.removedText = null
        }
    }

    private fun log(change: Change, textLength: Int) {
        changes.addLast(change)
        loggedChars += change.removedLength
        val maxChars = maxOf(MAX_LOGGED_CHARS, CHARS_PER_TEXT_CHAR * textLength)
        // What an undo that can still be redone needs is kept past the character cap, until an edit TextView records.
        val keepFrom = redoable.firstOrNull()?.start ?: Long.MAX_VALUE
        while (changes.size > 1 &&
            (changes.size > MAX_CHANGES || (loggedChars > maxChars && firstMoment < keepFrom))
        ) {
            val trimmed = changes.removeFirst()
            loggedChars -= (trimmed.removedText?.length ?: 0) + boxCost(trimmed)
            firstMoment++
        }
        if (oldestJumpStart < firstMoment) {
            jumpsByEnd.values.removeAll { it.start < firstMoment }
            redoable.removeAll { it.start < firstMoment }
            oldestJumpStart = jumpsByEnd.values.minOfOrNull { it.start } ?: Long.MAX_VALUE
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
        fun undo(start: Int, insertedLength: Int, removedText: String?): Boolean {
            val end = start + insertedLength
            if (removedText == null || start < 0 || end > length) {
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

        /** [boxes] at offsets of this text, moved to the current one where they sit in the part the two share. */
        fun unchangedOffsets(boxes: Map<CheckableSpan, Int>): Map<CheckableSpan, Int> = boxes.mapNotNull { (span, at) ->
            when {
                at < prefix -> span to at
                at >= length - suffix -> span to at - length + current.length
                else -> null
            }
        }.toMap()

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
        // Bounds for a long session. Undos and redos drop their own characters once they land, so these are spent on
        // edits, well past what TextView's 20 undo states reach.
        private const val MAX_UNDO_STATES = 20
        private const val MAX_CHANGES = 10_000
        private const val MAX_LOGGED_CHARS = 1_000_000L
        private const val CHARS_PER_TEXT_CHAR = 8L
        // What a logged box costs against the cap, about its memory in characters.
        private const val CHARS_PER_BOX = 8

        // Above TextView's change watcher (100) and DynamicLayout's (128).
        private const val FIRST_PRIORITY = 200
    }
}
