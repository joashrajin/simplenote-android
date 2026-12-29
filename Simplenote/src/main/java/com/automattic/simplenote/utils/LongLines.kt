package com.automattic.simplenote.utils

/**
 * Text that Android cannot lay out. It shapes a run of text with no place to break the shaping as one word: each of
 * its lines that is measured or drawn takes the whole run, and Android's layout cache keeps a copy of the run for each
 * of up to 5000 of them. For one run of 616,000 characters that is gigabytes of memory, and the system ends the app.
 */
object LongLines {
    /**
     * Chosen by what version 2.40 can still open, so that no note loses being edited: on a 3 GB emulator a run of this
     * length opens and scrolls at a peak of some 800 MB and is slow to type in, and at 160,000 the app stops
     * responding.
     */
    const val MAX_RUN_LENGTH = 120_000

    /** How much of a text too long to lay out is shown: little enough to lay out whatever is in it. */
    private const val START_LENGTH = 5_000

    /** The start of [text], to show in its place. Never ends in the middle of a character. */
    fun startOf(text: String): String {
        if (text.length <= START_LENGTH) {
            return text
        }

        val end = if (text[START_LENGTH - 1].isHighSurrogate()) START_LENGTH - 1 else START_LENGTH
        return text.substring(0, end) + "…"
    }

    /** Whether [text] has a run longer than [MAX_RUN_LENGTH]. */
    fun isTooLongToLayOut(text: CharSequence): Boolean {
        if (text.length <= MAX_RUN_LENGTH) {
            return false
        }

        var runStart = 0
        for (index in text.indices) {
            val char = text[index]
            if (endsRun(char)) {
                runStart = index + 1
            } else if (isIdeograph(char)) {
                runStart = index
            } else if (index - runStart >= MAX_RUN_LENGTH) {
                return true
            }
        }
        return false
    }

    // Line ends, and what Minikin's isWordBreakAfter() lists: spaces and the marks that set the text's direction.
    private fun endsRun(char: Char): Boolean = char == '\n' || char == ' ' ||
        char in '\u2000'..'\u200a' || char == '\u3000' || char == '\u200e' || char == '\u200f' ||
        char in '\u202a'..'\u202e' || char in '\u2066'..'\u2069'

    // Minikin also ends a run before each CJK ideograph, so text written in them has no long ones.
    private fun isIdeograph(char: Char): Boolean = char in '\u3400'..'\u9fff'
}
