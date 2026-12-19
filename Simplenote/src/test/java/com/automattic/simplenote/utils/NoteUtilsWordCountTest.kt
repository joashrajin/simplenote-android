package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.NumberFormat

class NoteUtilsWordCountTest {
    @Test
    fun wordCountDoesNotCountLeadingSeparatorAsAWord() {
        assertEquals(NumberFormat.getInstance().format(2), NoteUtils.getWordCount("# Heading\nbody"))
    }

    @Test
    fun wordCountPreservesExistingTokenRules() {
        assertEquals(NumberFormat.getInstance().format(4), NoteUtils.getWordCount("one, two-two 123"))
        assertEquals(NumberFormat.getInstance().format(0), NoteUtils.getWordCount("###"))
        assertEquals(NumberFormat.getInstance().format(0), NoteUtils.getWordCount(" \n\t"))
    }

    @Test
    fun wordCountMatchesLegacyRegexAcrossEdgeCases() {
        val legacyRegex = Regex("([\\W]+)")
        val samples = listOf(
            "",
            "   ",
            "a",
            "hello_world",
            "foo_123 bar-baz!qux",
            "---leading and trailing---",
            "line1\nline2\r\nline3\tline4",
            "café résumé naïve",
            "日本語 text 42",
            "a".repeat(500) + " " + "b".repeat(500),
        )

        for (sample in samples) {
            val expected = NumberFormat.getInstance().format(
                sample.trim().split(legacyRegex).count { it.isNotEmpty() }.toLong()
            )
            assertEquals("Mismatch for input: '$sample'", expected, NoteUtils.getWordCount(sample))
        }
    }
}
