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
            val text = "a".repeat(max) + space + "a".repeat(max)

            assertFalse("U+%04X".format(space.code), isTooLong(text))
        }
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
        assertFalse(isTooLong("a".repeat(max) + "\u6f22" + "a".repeat(max - 1)))
        assertTrue(isTooLong("\u6f22" + "a".repeat(max)))
    }

    @Test
    fun longNotesWithNormalLinesAreLaidOut() {
        val line = "Buy milk, eggs and bread on the way home. "
        assertFalse(isTooLong(line.repeat(20_000)))
        assertFalse(isTooLong((line.repeat(3) + "\n").repeat(5_000)))
    }

    @Test
    fun longAddressesAndSmallImagesAreLaidOut() {
        val image = Base64.getEncoder().encodeToString(ByteArray(6_000).also { Random(1).nextBytes(it) })
        val address = "https://example.com/search?q=" + "term%20".repeat(1_000)

        assertFalse(isTooLong("Title\n![image](data:image/png;base64,$image)\n$address\n".repeat(20)))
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
