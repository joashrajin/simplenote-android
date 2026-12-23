package com.automattic.simplenote.utils

import name.fraser.neil.plaintext.diff_match_patch
import name.fraser.neil.plaintext.diff_match_patch.Operation

/** [items] in place of the items from [start] to [end]. */
private data class Edit(val start: Int, val end: Int, val items: List<String>)

/**
 * What one side made of the lines of the base text: what each of them became, null if it was removed, and the lines
 * added before each of them and after the last one.
 */
private class LineChanges(val lines: Array<String?>, val added: Array<List<String>>)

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

// The marker of a checklist item or list item, which says nothing about which line became which.
private val LIST_MARKER = Regex("^\\s*+(?:- \\[[ xX]]|[-*+\u2022]|\\d++\\.)(?=\\s|$)")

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
            else -> merged.add(mergeLine(line, our ?: return null, their ?: return null) ?: return null)
        }
    }
    merged.addAll(mergeAdded(ours.added[baseLines.size], theirs.added[baseLines.size]))
    return merged.joinToString("\n")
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
    for (edit in edits) {
        val removed = base.subList(edit.start, edit.end)
        val items = keepSplitLinesWhole(removed, edit.items)
        val partners = partners(removed, items) ?: return null
        var next = 0
        partners.forEachIndexed { index, partner ->
            lines[edit.start + index] = if (partner < 0) null else items[partner]
            if (partner >= 0) {
                added[edit.start + index] = items.subList(next, partner)
                next = partner + 1
            }
        }
        added[edit.end] = items.subList(next, items.size)
    }
    return LineChanges(lines, added)
}

/** The text of [line] without its list marker and spaces. */
private fun textOf(line: String) = line.replaceFirst(LIST_MARKER, "").filterNot(Char::isWhitespace)

// A line that new lines split into pieces stays one, so that nothing the other side adds lands between them.
private fun keepSplitLinesWhole(before: List<String>, after: List<String>): List<String> {
    if (after.size < 2 || before.size.toLong() * after.size > MAX_PAIRINGS) {
        return after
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

// How alike two lines are, from 0 to 1000, by the pairs of characters they share.
private fun likeness(one: Set<Int>, other: Set<Int>): Int {
    if (one.isEmpty() || other.isEmpty()) {
        return 0
    }

    val (fewer, more) = if (one.size <= other.size) one to other else other to one
    return (2000L * fewer.count(more::contains) / (one.size + other.size)).toInt()
}

/**
 * Which of the [after] lines each of the [before] lines that they replace became, or -1: as many as there can be, in
 * order, choosing those that are most alike. Returns null if there are too many to compare.
 */
private fun partners(before: List<String>, after: List<String>): IntArray? {
    val isShorter = before.size <= after.size
    val short = if (isShorter) before else after
    val long = if (isShorter) after else before
    val matches = if (short.isEmpty() || short.size == long.size) {
        IntArray(short.size) { it }
    } else {
        mostAlike(short, long) ?: return null
    }
    if (isShorter) {
        return matches
    }

    val partners = IntArray(before.size) { -1 }
    matches.forEachIndexed { line, partner -> partners[partner] = line }
    return partners
}

/** The line of [long] for each line of [short], in order, or null if there are too many to compare. */
private fun mostAlike(short: List<String>, long: List<String>): IntArray? {
    // Each short line has one of the long lines from its own place to this many further on.
    val slack = long.size - short.size
    if (short.size.toLong() * (slack + 1) > MAX_PAIRINGS) {
        return null
    }

    val shortPairs = short.map { charPairs(textOf(it)) }
    val longPairs = long.map { charPairs(textOf(it)) }
    val scores = Array(short.size) { i -> IntArray(slack + 1) { likeness(shortPairs[i], longPairs[i + it]) } }

    // best[i][d] is the most alike that the short lines from i can be to the long lines from i + d on.
    val best = Array(short.size + 1) { IntArray(slack + 2) { -1 } }
    best[short.size].fill(0, 0, slack + 1)
    for (i in short.indices.reversed()) {
        for (d in slack downTo 0) {
            best[i][d] = maxOf(scores[i][d] + best[i + 1][d], best[i][d + 1])
        }
    }

    var d = 0
    return IntArray(short.size) { i ->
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

// Whether nothing is left of the line's text in what it was changed to.
private fun isRewritten(line: String, changed: String): Boolean {
    val old = textOf(line)
    val new = textOf(changed)
    return old.isNotEmpty() && old !in new && new !in old && likeness(charPairs(old), charPairs(new)) == 0
}

private fun mergeLine(line: String, our: String, their: String): String? {
    // Where words belong can't be told in a line that one side split, or rewrote until nothing of it was left.
    val cannotTell = listOf(our, their).any { '\n' in it || isRewritten(line, it) }
    return if (cannotTell) null else mergeWords(line, our, their)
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
