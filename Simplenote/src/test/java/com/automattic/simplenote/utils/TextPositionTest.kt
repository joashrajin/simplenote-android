package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class TextPositionTest {
    @Test
    fun textAddedBeforeAndAfterKeepsTheCursorInItsPlace() =
        assertMoved("Shopping list|\nmilk", "My shopping. Shopping list|\nmilk\neggs")

    @Test
    fun aCursorNextToAWordFromElsewhereDoesNotEndUpInsideIt() =
        assertMoved("one\nofb0.|\ntwo", "one, and more\nofb0.|\ntwo, and more")

    @Test
    fun textRemovedOnOneSideAndAddedOnTheOther() {
        assertMoved("a long first line\nthe cursor |is here\nend", "the cursor |is here\nend, and then some")
        assertMoved("start\nthe cursor |is here\nthe last line", "a new start of it all\nthe cursor |is here\n")
    }

    @Test
    fun aShorterTextThatStillHasTheCursorsPlaceDoesNotSendItToTheEnd() =
        assertMoved("a long line that goes away\nkeep this| word", "keep this| word\nadded")

    @Test
    fun aChangeRightBeforeTheCursorIsFoundByTheTextAfterIt() =
        assertMoved("one\ntwo |three four five\nsix", "0 one\ntwo, |three four five\nsix seven")

    @Test
    fun aChangeRightAfterTheCursorIsFoundByTheTextBeforeIt() =
        assertMoved("one\ntwo three| four five\nsix", "0 one\ntwo three|, 4 five\nsix seven")

    @Test
    fun textAddedAtTheCursorGoesAfterIt() = assertMoved("first line\nsecond|\nend", "1st line\nsecond| more\nend.")

    @Test
    fun textThatIsThereTwiceIsToldApartByWhatIsAroundIt() =
        assertMoved("a\n- [ ] milk|\nb\n- [ ] milk\nc", "aa\n- [ ] milk|\nb\n- [ ] milk\ncc")

    @Test
    fun textAddedAtTheCursorBetweenTwoLongLinesGoesAfterIt() = assertMoved(
        "the title\nthe first long line|\nthe second long line\n",
        "a title\nthe first long line| and more\nthe second long line\nend",
    )

    @Test
    fun aShortPieceFoundElsewhereIsNotTakenForTheText() {
        assertEquals(3, movedPosition("Xabcde", "abcdef", 3))
    }

    @Test
    fun aRewrittenLineDoesNotSendTheCursorToAnotherLine() {
        assertEquals(8, movedPosition(todo("get eggs"), todo("buy milk"), 8))
    }

    @Test
    fun aMatchFarFromWhereTheCursorCanBeIsNotTakenForIt() {
        val old = "first\nunique words here\n" + "-".repeat(200)
        val new = "First\n" + "=".repeat(200) + "\nunique words here"

        assertEquals(12, movedPosition(new, old, 12))
    }

    @Test
    fun aSelectionWhoseTextWasRewrittenBecomesACursor() {
        assertEquals(8 to 8, movedSelection(todo("get eggs"), todo("buy milk"), 5, 8))
        assertEquals(21 to 21, movedSelection(todo("can you get eggs"), todo("please buy milk"), 12, 20))
    }

    @Test
    fun aSelectionDoesNotTakeInTextAddedInsideIt() {
        assertEquals(28 to 28, movedSelection("one\n\nnew paragraph two three", "one two three", 0, 13))
    }

    @Test
    fun aSelectionMovesWithItsTextAndKeepsItsDirection() {
        val old = "Title\n\nMiddle paragraph.\n\nEnd"
        val new = "Big title\n\nMiddle paragraph.\n\nEnd. More"

        assertEquals(11 to 17, movedSelection(new, old, 7, 13))
        assertEquals(17 to 11, movedSelection(new, old, 13, 7))
    }

    /**
     * Random changes on both sides of a cursor, but not in the 16 characters on each side of it, so that its right
     * place is known. The words are few, so that much of the text is there more than once.
     */
    @Test(timeout = 60_000)
    fun aCursorIsNeverFurtherFromItsPlaceThanBefore() {
        val random = Random(7)
        var better = 0
        repeat(RUNS) { run ->
            val old = words(random, random.nextInt(1, 60))
            val offset = random.nextInt(old.length + 1)
            val from = (offset - GUARD).coerceAtLeast(0)
            val to = (offset + GUARD).coerceAtMost(old.length)
            val head = changed(random, old.substring(0, from))
            val new = head + old.substring(from, to) + changed(random, old.substring(to))
            val right = head.length + offset - from

            val off = abs(movedPosition(new, old, offset) - right)
            val offBefore = abs(trunkPosition(new, old, offset) - right)

            assertTrue("run $run: $offset of <$old> in <$new>: $off, before $offBefore", off <= offBefore)
            if (off < offBefore) better++
        }
        assertTrue("better in $better runs", better > RUNS / 20)
    }

    @Test(timeout = 60_000)
    fun aSelectionThatIsKeptHasTheSameTextAsBefore() {
        val random = Random(11)
        repeat(RUNS) { run ->
            val old = words(random, random.nextInt(1, 60))
            val start = random.nextInt(old.length + 1)
            val end = random.nextInt(old.length + 1)
            val new = changed(random, old)

            val (movedStart, movedEnd) = movedSelection(new, old, start, end)

            if (movedStart != movedEnd) {
                assertEquals(
                    "run $run: $start to $end of <$old> in <$new>",
                    old.substring(minOf(start, end), maxOf(start, end)),
                    new.substring(minOf(movedStart, movedEnd), maxOf(movedStart, movedEnd)),
                )
                assertEquals("run $run", start < end, movedStart < movedEnd)
            }
        }
    }

    @Test
    fun aWholeRewriteKeepsTheOffsetInsideTheText() {
        assertEquals(4, movedPosition("completely different", "nothing alike here", 4))
        assertEquals(3, movedPosition("new", "nothing alike here", 7))
    }

    @Test
    fun theCursorIsNeverPutInsideASurrogatePair() {
        assertMoved("ab \uD83D\uDE00 cursor| \uD83D\uDE00", "x\uD83D\uDE00 ab \uD83D\uDE00 cursor| \uD83D\uDE00!")
        // The offset stays for a rewrite, and here it is in the middle of the emoji.
        assertEquals(2, movedPosition("xy\uD83D\uDE00z", "abcdefg", 3))
    }

    @Test(timeout = 60_000)
    fun aVeryLongNoteIsQuickEnoughToTypeIn() {
        val random = Random(1)
        val words = buildString { while (length < LONG) append("w${random.nextInt(100_000)} ") }
        val middle = words.length / 2
        val repetitive = "a".repeat(LONG)
        val cases = listOf(
            Triple(words, "x${words}y", middle),
            Triple(words, words.reversed(), middle),
            Triple(repetitive, "b${repetitive}b", LONG / 2),
            Triple(repetitive, "b".repeat(LONG), LONG / 2),
        )

        val start = System.nanoTime()
        val moved = cases.map { (old, new, offset) -> movedPosition(new, old, offset) }
        val millis = (System.nanoTime() - start) / 1_000_000

        assertEquals(middle + 1, moved[0])
        // Each takes milliseconds. The bound is far above that, and far below what a diff of these texts can take.
        assertTrue("took $millis ms", millis < 5_000)
    }

    private fun todo(line: String) =
        "Todo\n$line\n" + (1..60).joinToString("") { "Line $it of the note is here\n" } + "buy bread\n"

    private fun words(random: Random, count: Int) =
        buildString { repeat(count) { append(WORDS.random(random)) } }

    private fun changed(random: Random, text: String): String {
        val result = StringBuilder(text)
        repeat(random.nextInt(4)) {
            val at = random.nextInt(result.length + 1)
            val removed = random.nextInt((result.length - at).coerceAtMost(40) + 1)
            result.replace(at, at + removed, words(random, random.nextInt(6)))
        }
        return result.toString()
    }

    /** What the editor did before the text next to the cursor was looked for. */
    private fun trunkPosition(new: String, old: String, offset: Int): Int {
        val shifted = offset + new.length - old.length
        return when {
            new.length < offset -> new.length
            new.take(offset) == old.take(offset) -> offset
            shifted >= 0 && new.substring(shifted) == old.substring(offset) -> shifted
            else -> offset
        }
    }

    /** Each text has a `|` where the cursor is. */
    private fun assertMoved(before: String, after: String) {
        val moved = movedPosition(after.replace("|", ""), before.replace("|", ""), before.indexOf('|'))

        assertEquals(after, StringBuilder(after.replace("|", "")).insert(moved, '|').toString())
    }

    private companion object {
        const val LONG = 600_000
        const val RUNS = 50_000
        const val GUARD = 16
        val WORDS = listOf("a ", "an ", "the ", "buy ", "milk", "bread", "\n", "\n- ", "to ", "do", ". ", "ab", "ba")
    }
}
