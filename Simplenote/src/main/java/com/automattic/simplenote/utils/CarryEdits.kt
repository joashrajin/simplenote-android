package com.automattic.simplenote.utils

import name.fraser.neil.plaintext.diff_match_patch
import name.fraser.neil.plaintext.diff_match_patch.Operation

/** [tokens] in place of the tokens from [start] to [end]. */
private data class TokenEdit(val start: Int, val end: Int, val tokens: List<String>)

// Scripts written without spaces between words: Thai, Japanese and Chinese. Each character is taken alone.
private const val UNSPACED = "\\u0E00-\\u0E7F\\u3040-\\u30FF\\u3400-\\u4DBF\\u4E00-\\u9FFF"

// A word, or any other single character, including one that takes two chars such as an emoji. A number with its
// separators, as in 10:30 or 3.50, is one word, and so is one with an apostrophe.
private val TOKEN = Regex(
    "(?:(?![$UNSPACED])[\\p{L}\\p{M}\\p{N}]|(?<=\\p{N})[.,:/-](?=\\p{N})|(?<=\\p{L})['\\u2019](?=\\p{L}))+|[\\s\\S]"
)
private val SPACED_WORD = Regex("^(?![$UNSPACED])[\\p{L}\\p{M}\\p{N}]")
private val LETTER_OR_NUMBER = Regex("[\\p{L}\\p{N}]")

// One char per distinct token, leaving out the surrogates.
private const val MAX_TOKENS = 60_000

/**
 * Makes the edit that turned [base] into [edited] on [newest] too, which another change made of [base]. Returns null
 * if both changed the same words, or wrote at one place with nothing between, so that neither side's words are lost or
 * run into the other's.
 */
fun carryEdits(base: String, edited: String, newest: String): String? {
    if (edited == base) {
        return newest
    }

    if (newest == base || newest == edited) {
        return edited
    }

    val symbols = HashMap<String, Char>()
    val words = ArrayList<String>()
    fun encode(text: String): Pair<List<String>, String> {
        val tokens = TOKEN.findAll(text).map { it.value }.toList()
        val encoded = StringBuilder(tokens.size)
        for (token in tokens) {
            encoded.append(
                symbols.getOrPut(token) {
                    words.add(token)
                    val index = words.size
                    (if (index < Char.MIN_SURROGATE.code) index else index + 0x800).toChar()
                }
            )
        }
        return tokens to encoded.toString()
    }

    val (baseTokens, encodedBase) = encode(base)
    val (editedTokens, encodedEdited) = encode(edited)
    val (newestTokens, encodedNewest) = encode(newest)
    if (words.size > MAX_TOKENS) {
        return null
    }

    val ours = tokenEdits(baseTokens, encodedBase, encodedEdited, editedTokens)
    val theirs = tokenEdits(baseTokens, encodedBase, encodedNewest, newestTokens)
    return mergeEdits(baseTokens, ours, theirs)
}

// Two such words are never next to each other in one text, because TOKEN takes them as one.
private fun isSpacedWord(token: String) = SPACED_WORD.containsMatchIn(token)

private fun hasText(tokens: List<String>) = tokens.any { LETTER_OR_NUMBER.containsMatchIn(it) }

private fun TokenEdit.isInsertion() = start == end

/** Whether both edits change the same words, or one adds words at the edge of words that the other removes. */
private fun clashes(base: List<String>, one: TokenEdit, other: TokenEdit): Boolean {
    fun addsAtEdgeOfRemoved(added: TokenEdit, removed: TokenEdit) =
        added.isInsertion() && hasText(added.tokens) && removed.tokens.isEmpty() &&
            (added.start == removed.start || added.start == removed.end) &&
            hasText(base.subList(removed.start, removed.end))

    return (one.start < other.end && other.start < one.end) ||
        addsAtEdgeOfRemoved(one, other) || addsAtEdgeOfRemoved(other, one)
}

// Two insertions at one place where one only goes further than the other, so that the longer one has both.
private fun TokenEdit.repeats(other: TokenEdit): Boolean {
    if (!isInsertion() || !other.isInsertion() || start != other.start) {
        return false
    }

    val (short, long) = listOf(tokens, other.tokens).sortedBy { it.size }
    return long.subList(0, short.size) == short || long.subList(long.size - short.size, long.size) == short
}

/** Makes both sides' edits on [base], or returns null if that would lose words or run them together. */
private fun mergeEdits(base: List<String>, ours: List<TokenEdit>, theirs: List<TokenEdit>): String? {
    if (ours.any { our -> theirs.any { their -> our != their && !our.repeats(their) && clashes(base, our, their) } }) {
        return null
    }

    // Where both inserted at one place and one went further, only the longer insertion is made.
    val edits = theirs.toMutableList()
    val ourOwn = HashSet<TokenEdit>()
    for (our in ours) {
        val match = edits.indexOfFirst { it == our || it.repeats(our) }
        if (match < 0) {
            edits.add(our)
            ourOwn.add(our)
        } else if (edits[match].tokens.size < our.tokens.size) {
            edits[match] = our
        }
    }

    // At one place, insertions go before what is replaced, and this editor's go first: they continue its text.
    edits.sortWith(compareBy({ it.start }, { it.end }, { it !in ourOwn }))

    // What one side wrote runs straight into what the other wrote, on one line and with no space between.
    val isGlued = edits.zipWithNext().any { (first, second) ->
        first.end == second.start && (first in ourOwn) != (second in ourOwn) &&
            first.tokens.lastOrNull()?.isBlank() == false && second.tokens.firstOrNull()?.isBlank() == false
    }
    if (isGlued) {
        return null
    }

    val merged = ArrayList<String>(base.size)
    var position = 0
    for (edit in edits) {
        merged.addAll(base.subList(position, edit.start))
        merged.addAll(edit.tokens)
        position = edit.end
    }
    merged.addAll(base.subList(position, base.size))

    val hasJoinedWords = (1 until merged.size).any { isSpacedWord(merged[it - 1]) && isSpacedWord(merged[it]) }
    return if (hasJoinedWords) null else merged.joinToString("")
}

private fun tokenEdits(
    base: List<String>,
    encodedBase: String,
    encodedChanged: String,
    changedTokens: List<String>
): List<TokenEdit> {
    val edits = ArrayList<TokenEdit>()
    var position = 0
    var changedPosition = 0
    var start = -1
    var changedStart = 0
    fun addEdit() {
        if (start >= 0) {
            edits.add(TokenEdit(start, position, changedTokens.subList(changedStart, changedPosition).toList()))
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

    var previousEnd = 0
    return edits.map { edit -> atLineStart(base, edit, previousEnd).also { previousEnd = edit.end } }
}

/**
 * A line added or removed whole can come out of the diff starting part way into a line, such as after the next line's
 * checkbox. Moves it back to the start of the line, where it reads the same, but not into what ends at [after].
 */
private fun atLineStart(base: List<String>, edit: TokenEdit, after: Int): TokenEdit {
    val isInsertion = edit.isInsertion()
    val changed = if (isInsertion) edit.tokens else base.subList(edit.start, edit.end)
    if ((!isInsertion && edit.tokens.isNotEmpty()) || "\n" !in changed) {
        return edit
    }

    fun isLineStart(position: Int) = position == 0 || base[position - 1] == "\n"
    var back = 0
    while (!isLineStart(edit.start - back) && edit.start - back > after) {
        val last = if (isInsertion) changed[changed.lastIndex - back % changed.size] else base[edit.end - 1 - back]
        if (base[edit.start - 1 - back] != last) {
            return edit
        }
        back++
    }

    if (!isLineStart(edit.start - back)) {
        return edit
    }

    val turned = if (edit.tokens.isEmpty()) 0 else back % edit.tokens.size
    return TokenEdit(edit.start - back, edit.end - back, edit.tokens.takeLast(turned) + edit.tokens.dropLast(turned))
}
