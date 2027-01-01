package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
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
    fun ofTwoPlacesWithTheSameTextTheNearerOneWins() =
        assertMoved("a\n- [ ] milk|\nb\n- [ ] milk\nc", "aa\n- [ ] milk|\nb\n- [ ] milk\ncc")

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
        assertEquals(2, findByContext("xy\uD83D\uDE00z", 3, "", ""))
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

    /** Each text has a `|` where the cursor is. */
    private fun assertMoved(before: String, after: String) {
        val moved = movedPosition(after.replace("|", ""), before.replace("|", ""), before.indexOf('|'))

        assertEquals(after, StringBuilder(after.replace("|", "")).insert(moved, '|').toString())
    }

    private companion object {
        const val LONG = 600_000
    }
}
