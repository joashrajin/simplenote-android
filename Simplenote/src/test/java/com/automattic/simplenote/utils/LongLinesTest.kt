package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.Random

class LongLinesTest {
    private val max = LongLines.MAX_RUN_LENGTH

    @Test
    fun aRunAsLongAsTheLimitIsLaidOut() {
        assertFalse(isTooLong("a".repeat(max - 1)))
        assertFalse(isTooLong("a".repeat(max)))
        assertTrue(isTooLong("a".repeat(max + 1)))
    }

    @Test
    fun aRunCountsFromWhereItStarts() {
        assertFalse(isTooLong("Title\n\n" + "a".repeat(max) + "\nend"))
        assertTrue(isTooLong("Title\n\n" + "a".repeat(max + 1) + "\nend"))
        assertFalse(isTooLong("a ".repeat(max) + "a".repeat(max)))
    }

    @Test
    fun lineEndsAndSpacesEndARun() {
        for (space in listOf('\n', ' ', '\u2000', '\u200a', '\u3000', '\u200e', '\u200f', '\u202a', '\u2069')) {
            val text = "a".repeat(max / 5 * 3) + space + "a".repeat(max / 5 * 4)

            assertFalse("U+%04X".format(space.code), isTooLong(text))
        }
    }

    // The squares of these add up to 1.75 times that of the longest run allowed, which is as much as may be.
    @Test
    fun longRunsAddUpByTheirSquaresToTheMostAllowed() {
        val runs = listOf(max, max / 6 * 5, max / 6, max / 6).map { "a".repeat(it) }

        assertFalse(isTooLong(runs.joinToString("\n")))
        assertFalse(isTooLong(runs.reversed().joinToString(" ")))
        assertTrue(isTooLong(runs.joinToString("\n") + "a"))
    }

    // Notes whose memory and time were measured in the app and in 2.40: these could still be edited in 2.40.
    @Test
    fun severalLongLinesThatCouldBeEditedBeforeStillCan() {
        val notes = listOf(2 to 84_000, 4 to 60_000, 8 to 42_000, 3 to 85_000)
        val nearTheMost = listOf(2 to 105_000, 5 to 70_000, 14 to 42_000, 2 to 112_000)

        for ((count, length) in notes + nearTheMost) {
            assertFalse("$count x $length", isTooLong(("a".repeat(length) + "\n").repeat(count)))
        }
    }

    // And these froze it.
    @Test
    fun severalLongLinesThatFrozeTheAppAreTooMuchTogether() {
        for ((count, length) in listOf(2 to 119_000, 4 to 85_000, 4 to 119_000, 8 to 119_000)) {
            assertTrue("$count x $length", isTooLong(("a".repeat(length) + "\n").repeat(count)))
        }
    }

    @Test
    fun runsTooShortToCountDoNotAddUp() {
        val run = "a".repeat(LongLines.MIN_COUNTED_RUN_LENGTH) + "\n"

        assertFalse(isTooLong(run.repeat(500)))
    }

    @Test
    fun runsJustLongEnoughToCountAddUp() {
        val length = LongLines.MIN_COUNTED_RUN_LENGTH + 1
        val run = "a".repeat(length) + "\n"
        val most = (1L * max * max * 7 / 4 / (1L * length * length)).toInt()

        assertFalse(isTooLong(run.repeat(most)))
        assertTrue(isTooLong(run.repeat(most + 1)))
    }

    // Android shapes what is on both sides of these as one.
    @Test
    fun otherSpacingAndPunctuationDoNotEndARun() {
        for (char in listOf('\t', '\r', '\u00a0', '\u200b', '\u2028', '/', '-', ',', '.', '\u3042', '\u3002')) {
            val text = "a".repeat(max / 2) + char + "a".repeat(max / 2 + 1)

            assertTrue("U+%04X".format(char.code), isTooLong(text))
        }
    }

    @Test
    fun textInIdeographsHasNoLongRun() {
        assertFalse(isTooLong("\u6f22\u5b57".repeat(max)))
        assertFalse(isTooLong("a".repeat(max) + "\u6f22" + "a".repeat(LongLines.MIN_COUNTED_RUN_LENGTH - 1)))
        assertTrue(isTooLong("\u6f22" + "a".repeat(max)))
    }

    @Test
    fun longNotesWithNormalLinesAreLaidOut() {
        val line = "Buy milk, eggs and bread on the way home. "
        assertFalse(isTooLong(line.repeat(20_000)))
        assertFalse(isTooLong((line.repeat(3) + "\n").repeat(5_000)))
    }

    @Test
    fun longAddressesAndSmallImagesAreLaidOutHoweverMany() {
        val image = Base64.getEncoder().encodeToString(ByteArray(6_000).also { Random(1).nextBytes(it) })
        val address = "https://example.com/search?q=" + "term%20".repeat(1_000)

        assertFalse(isTooLong("Title\n![image](data:image/png;base64,$image)\n$address\n".repeat(200)))
    }

    @Test
    fun theStartOfAShortTextIsAllOfIt() {
        assertEquals("abc", LongLines.startOf("abc"))
    }

    @Test
    fun theStartOfALongTextSaysThatItGoesOn() {
        assertEquals("a".repeat(5_000) + "…", LongLines.startOf("a".repeat(max + 1)))
    }

    @Test
    fun theStartDoesNotCutACharacterInTwo() {
        val text = "a".repeat(4_999) + "\ud83d\ude00".repeat(20_000)

        assertEquals("a".repeat(4_999) + "…", LongLines.startOf(text))
    }

    private fun isTooLong(text: String) = LongLines.isTooLongToLayOut(text)
}
