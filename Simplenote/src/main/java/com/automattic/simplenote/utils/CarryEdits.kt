package com.automattic.simplenote.utils

import name.fraser.neil.plaintext.diff_match_patch
import name.fraser.neil.plaintext.diff_match_patch.Operation

/** [items] in place of the items from [start] to [end]. */
private data class Edit(val start: Int, val end: Int, val items: List<String>)

/** The text of a line without its list marker and spaces, and the pairs of characters in it. */
private class LineText(line: String) {
    val text = textOf(line)
    val pairs = charPairs(text)
}

/** Lines that one side replaced by others, its [items], where a line split in pieces is one item. */
private class Block(val removed: List<String>, val items: List<String>) {
    val before by lazy { removed.map(::LineText) }
    val after by lazy { items.map(::LineText) }
}

/**
 * What one side made of the lines of the base text: what each of them became, null if it was removed, the lines added
 * before each of them and after the last one, and the block that each replaced line was in.
 */
private class LineChanges(val lines: Array<String?>, val added: Array<List<String>>, val blocks: Array<Block?>) {
    fun isReplacedAlone(index: Int) = blocks[index]?.removed?.size == 1

    /**
     * Whether it is clear that [line], the one at [index], became what this side has there: it kept at least half of
     * it, or only lost some, and no other line that was removed or added with them is as close to either.
     */
    fun isClear(index: Int, line: String): Boolean {
        val changed = lines[index] ?: return false
        val block = blocks[index] ?: return false
        val old = LineText(line)
        val new = LineText(changed)
        // Where the words of a split line belong can't be told.
        if ('\n' in changed) {
            return false
        }

        if (old.text.isEmpty()) {
            return block.removed.size == 1 && block.items.size == 1
        }

        val score = score(old, new)
        val isKept = kept(old, new) >= HALF || (new.text.isNotEmpty() && new.text in old.text)
        return isKept && block.after.count { score(old, it) >= score } == 1 &&
            block.before.count { score(it, new) >= score } == 1
    }
}

/** Gives each distinct item one char, so that diff_match_patch can compare texts item by item. */
private class Symbols {
    private val symbols = HashMap<String, Char>()

    /** Returns null if there are more distinct items than chars for them. */
    fun encode(items: List<String>): String? {
        val encoded = StringBuilder(items.size)
        for (item in items) {
            var symbol = symbols[item]
            if (symbol == null) {
                if (symbols.size >= MAX_SYMBOLS) {
                    return null
                }

                // Leaves out the surrogates.
                val index = symbols.size + 1
                symbol = (if (index < Char.MIN_SURROGATE.code) index else index + 0x800).toChar()
                symbols[item] = symbol
            }
            encoded.append(symbol)
        }
        return encoded.toString()
    }
}

private const val MAX_SYMBOLS = 60_000

// The most pairs of an old and a new line that are compared to tell which became which.
private const val MAX_PAIRINGS = 40_000

private const val HALF = 50
private const val PERCENT = 100

// The marker of a checklist item or list item, which says nothing about which line became which.
private val LIST_MARKER = Regex("^\\s*+(?:- \\[[ xX]?\\]|[-*+\u2022]|\\d++\\.)(?=\\s|$)")

// Scripts written without spaces between words: Thai, Japanese and Chinese. Each character is taken alone.
private val UNSPACED = listOf(0x0E00..0x0E7F, 0x3040..0x30FF, 0x3400..0x4DBF, 0x4E00..0x9FFF)

private val OTHER_WORD_TYPES = setOf(
    Character.NON_SPACING_MARK,
    Character.ENCLOSING_MARK,
    Character.COMBINING_SPACING_MARK,
    Character.LETTER_NUMBER,
    Character.OTHER_NUMBER
).map { it.toInt() }

/**
 * Makes the edit that turned [base] into [edited] on [newest] too, which another change made of [base]. Lines are put
 * together whole, and word by word only where both changed the same line. Returns null if both changed the same words,
 * or wrote at one place with nothing between, or if it can't be told which line a change belongs to, so that neither
 * side's words are lost, run into the other's or moved to another line.
 */
fun carryEdits(base: String, edited: String, newest: String): String? {
    if (edited == base) {
        return newest
    }

    if (newest == base || newest == edited) {
        return edited
    }

    val baseLines = base.split('\n')
    val symbols = Symbols()
    val ours = lineChanges(baseLines, edited.split('\n'), symbols) ?: return null
    val theirs = lineChanges(baseLines, newest.split('\n'), symbols) ?: return null

    val merged = ArrayList<String>(baseLines.size)
    for ((index, line) in baseLines.withIndex()) {
        merged.addAll(mergeAdded(ours.added[index], theirs.added[index]))
        val our = ours.lines[index]
        val their = theirs.lines[index]
        when {
            our == their || their == line -> our?.let(merged::add)
            our == line -> their?.let(merged::add)
            else -> {
                // Only where the line was replaced on its own: with others, where the words belong can't be told.
                val isAlone = ours.isReplacedAlone(index) && theirs.isReplacedAlone(index)
                val both = if (isAlone) bothFilled(line, our, their) else null
                if (both != null) {
                    merged.addAll(both)
                    continue
                }

                if (!ours.isClear(index, line) || !theirs.isClear(index, line)) {
                    return null
                }

                merged.add(mergeWords(line, our ?: return null, their ?: return null) ?: return null)
            }
        }
    }
    merged.addAll(mergeAdded(ours.added[baseLines.size], theirs.added[baseLines.size]))
    return merged.joinToString("\n")
}

// The lines to keep where each side wrote its own where there was no text, e.g. on an empty checklist item, or null
// if that isn't what happened. One text that goes on from the other is the same typing, further on.
private fun bothFilled(line: String, our: String?, their: String?): List<String>? {
    if (our == null || their == null || textOf(line).isNotEmpty()) {
        return null
    }

    val ourLines = our.split('\n')
    val theirLines = their.split('\n')
    val ours = textOf(our)
    val theirs = textOf(their)
    val isEachItsOwn = ours.isNotEmpty() && theirs.isNotEmpty() && !ours.startsWith(theirs) && !theirs.startsWith(ours)
    return if (ourLines.isAtAnEndOf(theirLines) || theirLines.isAtAnEndOf(ourLines) || isEachItsOwn) {
        mergeAdded(ourLines, theirLines)
    } else {
        null
    }
}

/** The edits that turn [base] into [changed], or null if there is too much in them to compare. */
private fun edits(base: List<String>, changed: List<String>, symbols: Symbols): List<Edit>? {
    val encodedBase = symbols.encode(base) ?: return null
    val encodedChanged = symbols.encode(changed) ?: return null

    val edits = ArrayList<Edit>()
    var position = 0
    var changedPosition = 0
    var start = -1
    var changedStart = 0
    fun addEdit() {
        if (start >= 0) {
            edits.add(Edit(start, position, changed.subList(changedStart, changedPosition).toList()))
            start = -1
        }
    }

    for (diff in diff_match_patch().diff_main(encodedBase, encodedChanged, false)) {
        if (diff.operation == Operation.EQUAL) {
            addEdit()
            position += diff.text.length
            changedPosition += diff.text.length
            continue
        }

        if (start < 0) {
            start = position
            changedStart = changedPosition
        }

        if (diff.operation == Operation.DELETE) {
            position += diff.text.length
        } else {
            changedPosition += diff.text.length
        }
    }
    addEdit()
    return edits
}

private fun lineChanges(base: List<String>, changed: List<String>, symbols: Symbols): LineChanges? {
    val edits = edits(base, changed, symbols) ?: return null
    val lines = Array<String?>(base.size) { base[it] }
    val added = Array(base.size + 1) { emptyList<String>() }
    val blocks = arrayOfNulls<Block>(base.size)
    for (edit in edits) {
        val removed = base.subList(edit.start, edit.end)
        val items = keepSplitLinesWhole(removed, edit.items)
        val block = Block(removed, items)
        val partners = partners(block) ?: return null
        var next = 0
        partners.forEachIndexed { index, partner ->
            blocks[edit.start + index] = block
            lines[edit.start + index] = if (partner < 0) null else items[partner]
            if (partner >= 0) {
                added[edit.start + index] = items.subList(next, partner)
                next = partner + 1
            }
        }
        added[edit.end] = items.subList(next, items.size)
    }
    return LineChanges(lines, added, blocks)
}

/** The text of [line] without its list marker and spaces. */
private fun textOf(line: String) = line.replaceFirst(LIST_MARKER, "").filterNot(Char::isWhitespace)

// A line that new lines split into pieces stays one, so that nothing the other side adds lands between them.
private fun keepSplitLinesWhole(before: List<String>, after: List<String>): List<String> {
    if (after.size < 2 || before.size.toLong() * after.size > MAX_PAIRINGS) {
        return after
    }

    // All that was written on a line with no text stays together.
    if (before.size == 1 && textOf(before[0]).isEmpty()) {
        return listOf(after.joinToString("\n"))
    }

    val texts = before.map(::textOf).filterTo(HashSet()) { it.isNotEmpty() }
    val kept = ArrayList<String>(after.size)
    var start = 0
    while (start < after.size) {
        val end = endOfSplit(after, start, texts)
        kept.add(after.subList(start, end).joinToString("\n"))
        start = end
    }
    return kept
}

/** Where the pieces of one of [texts] that start at [start] end, or just after [start] if none do. */
private fun endOfSplit(lines: List<String>, start: Int, texts: Set<String>): Int {
    var joined = textOf(lines[start])
    if (joined.isEmpty() || joined in texts) {
        return start + 1
    }

    var end = start + 1
    while (end < lines.size && texts.any { it.startsWith(joined) }) {
        joined += textOf(lines[end])
        end++
        if (joined in texts) {
            return end
        }
    }
    return start + 1
}

/** The pairs of characters in [text], or its one character. */
private fun charPairs(text: String): Set<Int> = if (text.length < 2) {
    text.mapTo(HashSet()) { it.code }
} else {
    (1 until text.length).mapTo(HashSet()) { (text[it - 1].code shl Char.SIZE_BITS) or text[it].code }
}

// Counted over the smaller set, as one very long line can be compared with thousands of short ones.
private fun shared(one: Set<Int>, other: Set<Int>) =
    if (one.size <= other.size) one.count(other::contains) else other.count(one::contains)

// How alike two lines are, in percent, by the pairs of characters they share.
private fun likeness(one: Set<Int>, other: Set<Int>): Int {
    if (one.isEmpty() || other.isEmpty()) {
        return 0
    }

    return 2 * PERCENT * shared(one, other) / (one.size + other.size)
}

// How much of the old line's text is left in the new one, in percent.
private fun kept(old: LineText, new: LineText): Int {
    if (old.pairs.isEmpty()) {
        return 0
    }

    return if (old.text in new.text) PERCENT else PERCENT * shared(old.pairs, new.pairs) / old.pairs.size
}

// How likely it is that the old line became the new one: what is left of it counts before how alike they are.
private fun score(old: LineText, new: LineText) = kept(old, new) * (PERCENT + 1) + likeness(old.pairs, new.pairs)

/**
 * Which of the new lines of [block] each of the lines that they replace became, or -1: as many as there can be, in
 * order, choosing the most likely. Returns null if there are too many to compare.
 */
private fun partners(block: Block): IntArray? {
    val isShorter = block.removed.size <= block.items.size
    val short = minOf(block.removed.size, block.items.size)
    val long = maxOf(block.removed.size, block.items.size)
    val matches = if (short == 0 || short == long) {
        IntArray(short) { it }
    } else {
        mostLikely(short, long) { i, j ->
            if (isShorter) score(block.before[i], block.after[j]) else score(block.before[j], block.after[i])
        } ?: return null
    }
    if (isShorter) {
        return matches
    }

    val partners = IntArray(block.removed.size) { -1 }
    matches.forEachIndexed { line, partner -> partners[partner] = line }
    return partners
}

/** The one of [long] lines for each of [short] lines, in order, or null if there are too many to compare. */
private fun mostLikely(short: Int, long: Int, score: (Int, Int) -> Int): IntArray? {
    // Each short line has one of the long lines from its own place to this many further on.
    val slack = long - short
    if (short.toLong() * (slack + 1) > MAX_PAIRINGS) {
        return null
    }

    val scores = Array(short) { i -> IntArray(slack + 1) { score(i, i + it) } }

    // best[i][d] is the most that the short lines from i can score with the long lines from i + d on.
    val best = Array(short + 1) { IntArray(slack + 2) { -1 } }
    best[short].fill(0, 0, slack + 1)
    for (i in short - 1 downTo 0) {
        for (d in slack downTo 0) {
            best[i][d] = maxOf(scores[i][d] + best[i + 1][d], best[i][d + 1])
        }
    }

    var d = 0
    return IntArray(short) { i ->
        while (best[i][d] != scores[i][d] + best[i + 1][d]) {
            d++
        }
        i + d
    }
}

// Where one side's new lines start or end with all of the other's, those are the same lines.
private fun mergeAdded(ours: List<String>, theirs: List<String>) = when {
    ours.isAtAnEndOf(theirs) -> theirs
    theirs.isAtAnEndOf(ours) -> ours
    // This editor's go first: they continue its text.
    else -> ours + theirs
}

private fun List<String>.isAtAnEndOf(other: List<String>) =
    size <= other.size && (other.subList(0, size) == this || other.subList(other.size - size, other.size) == this)

private fun isWordChar(codePoint: Int) = UNSPACED.none { codePoint in it } &&
    (Character.isLetterOrDigit(codePoint) || Character.getType(codePoint) in OTHER_WORD_TYPES)

// A number with its separators, as in 10:30 or 3.50, is one word, and so is one with an apostrophe.
private fun joinsWord(line: String, at: Int): Boolean {
    if (at + 1 >= line.length) {
        return false
    }

    val before = line.codePointBefore(at)
    val after = line.codePointAt(at + 1)
    return when (line[at]) {
        '.', ',', ':', '/', '-' -> Character.isDigit(before) && Character.isDigit(after)
        '\'', '\u2019' -> Character.isLetter(before) && Character.isLetter(after) && isWordChar(after)
        else -> false
    }
}

// A word, or any other single character, including one that takes two chars such as an emoji. Read by hand: a regular
// expression gave up part way through a very long word and left the rest of the text out.
private fun words(line: String): List<String> {
    val words = ArrayList<String>()
    var start = 0
    while (start < line.length) {
        val first = line.codePointAt(start)
        var end = start + Character.charCount(first)
        while (isWordChar(first) && end < line.length) {
            val next = line.codePointAt(end)
            end += when {
                isWordChar(next) -> Character.charCount(next)
                joinsWord(line, end) -> 1
                else -> break
            }
        }
        words.add(line.substring(start, end))
        start = end
    }
    return words
}

private fun isText(word: String) = Character.isLetterOrDigit(word.codePointAt(0))

private fun Edit.isInsertion() = start == end

/** Whether both edits change the same words, or one adds something at the edge of words that the other removes. */
private fun clashes(base: List<String>, one: Edit, other: Edit): Boolean {
    fun addsAtEdgeOfRemoved(added: Edit, removed: Edit) =
        added.isInsertion() && added.items.any { it.isNotBlank() } && removed.items.isEmpty() &&
            (added.start == removed.start || added.start == removed.end) &&
            base.subList(removed.start, removed.end).any(::isText)

    return (one.start < other.end && other.start < one.end) ||
        addsAtEdgeOfRemoved(one, other) || addsAtEdgeOfRemoved(other, one)
}

// Two insertions at one place where one only goes further than the other, so that the longer one has both.
private fun Edit.repeats(other: Edit): Boolean {
    if (!isInsertion() || !other.isInsertion() || start != other.start) {
        return false
    }

    return items.isAtAnEndOf(other.items) || other.items.isAtAnEndOf(items)
}

/** Puts both sides' changes to one line together, or returns null if that would lose words or run them together. */
private fun mergeWords(line: String, our: String, their: String): String? {
    val symbols = Symbols()
    val base = words(line)
    val ours = edits(base, words(our), symbols) ?: return null
    val theirs = edits(base, words(their), symbols) ?: return null
    if (ours.any { a -> theirs.any { b -> a != b && !a.repeats(b) && clashes(base, a, b) } }) {
        return null
    }

    // Where both inserted at one place and one went further, only the longer insertion is made.
    val edits = theirs.toMutableList()
    val ourOwn = HashSet<Edit>()
    for (edit in ours) {
        val match = edits.indexOfFirst { it == edit || it.repeats(edit) }
        if (match < 0) {
            edits.add(edit)
            ourOwn.add(edit)
        } else if (edits[match].items.size < edit.items.size) {
            edits[match] = edit
        }
    }

    // At one place, insertions go before what is replaced, and this editor's go first: they continue its text.
    edits.sortWith(compareBy({ it.start }, { it.end }, { it !in ourOwn }))

    // What one side wrote runs straight into what the other wrote, with no space between.
    val isGlued = edits.zipWithNext().any { (first, second) ->
        first.end == second.start && (first in ourOwn) != (second in ourOwn) &&
            first.items.lastOrNull()?.isBlank() == false && second.items.firstOrNull()?.isBlank() == false
    }
    if (isGlued) {
        return null
    }

    val merged = ArrayList<String>(base.size)
    var position = 0
    for (edit in edits) {
        merged.addAll(base.subList(position, edit.start))
        merged.addAll(edit.items)
        position = edit.end
    }
    merged.addAll(base.subList(position, base.size))

    // Two words are never next to each other in one text, because words() takes them as one.
    fun isSpacedWord(word: String) = isWordChar(word.codePointAt(0))
    val hasJoinedWords = (1 until merged.size).any { isSpacedWord(merged[it - 1]) && isSpacedWord(merged[it]) }
    return if (hasJoinedWords) null else merged.joinToString("")
}
