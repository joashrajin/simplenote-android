package com.automattic.simplenote.utils

import name.fraser.neil.plaintext.diff_match_patch
import name.fraser.neil.plaintext.diff_match_patch.Operation

/** [tokens] in place of the tokens from [start] to [end]. */
private data class TokenEdit(val start: Int, val end: Int, val tokens: List<String>)

// A word, or any other single character, including one that takes two chars such as an emoji.
private val TOKEN = Regex("[\\p{L}\\p{M}\\p{N}]+|[\\s\\S]")
private val WORD_START = Regex("^[\\p{L}\\p{M}\\p{N}]")

// One char per distinct token, leaving out the surrogates.
private const val MAX_TOKENS = 60_000

/**
 * Makes the edit that turned [base] into [edited] on [newest] too, which another change made of [base]. Returns null
 * if both changed the same words, so that neither side's words are lost or run into the other's.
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

    val ours = tokenEdits(encodedBase, encodedEdited, editedTokens)
    val theirs = tokenEdits(encodedBase, encodedNewest, newestTokens)
    return mergeEdits(baseTokens, ours, theirs)
}

// Two words are never next to each other in one text, because TOKEN takes them as one.
private fun isWord(token: String?) = token != null && WORD_START.containsMatchIn(token)

private fun TokenEdit.isInsertion() = start == end

/** Whether both edits change the same words, or one adds words at the edge of words that the other removes. */
private fun clashes(base: List<String>, one: TokenEdit, other: TokenEdit): Boolean {
    fun addsAtEdgeOfRemoved(added: TokenEdit, removed: TokenEdit) =
        added.isInsertion() && added.tokens.any { isWord(it) } && removed.tokens.isEmpty() &&
            (added.start == removed.start || added.start == removed.end) &&
            base.subList(removed.start, removed.end).any { isWord(it) }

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
    val merged = ArrayList<String>(base.size)
    var position = 0
    for (edit in edits) {
        merged.addAll(base.subList(position, edit.start))
        merged.addAll(edit.tokens)
        position = edit.end
    }
    merged.addAll(base.subList(position, base.size))

    val hasJoinedWords = (1 until merged.size).any { isWord(merged[it - 1]) && isWord(merged[it]) }
    return if (hasJoinedWords) null else merged.joinToString("")
}

private fun tokenEdits(base: String, changed: String, changedTokens: List<String>): List<TokenEdit> {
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

    for (diff in diff_match_patch().diff_main(base, changed, false)) {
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
