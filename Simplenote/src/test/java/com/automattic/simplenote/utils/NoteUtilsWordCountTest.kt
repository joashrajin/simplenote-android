package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        val samples = listOf(
            "",
            " ",
            "   \n\t\r  ",
            "a",
            "_",
            "___",
            "hello_world",
            "_leading_and_trailing_",
            "one-two-three",
            "don't stop",
            "a1_b2 0 99",
            "!@#\$%^&*()-+=[]{}|;:'\",.<>?/`~",
            "!hello!",
            "---a---b---",
            "\u00A0hello\u00A0world\u00A0",
            "\u2003hello\u2003\u3000world\u3000",
            "café",
            "naïve über résumé",
            "abcédef",
            "こんにちは世界",
            "Привет мир",
            "hello😀world",
            "😀",
            "👨‍👩‍👧‍👦",
            "prefix🚀middle🎉suffix",
            "# Title\n\n- [ ] item_1\n- [x] item-2 (100%)\n\nFooter."
        )

        for (sample in samples) {
            assertEquals(
                "Mismatch for input: ${sample.replace("\n", "\\n")}",
                legacyRegexWordCount(sample),
                NoteUtils.getWordCount(sample)
            )
        }
    }

    @Test
    fun wordCountFormatsLargeCountAndOutperformsLegacyRegex() {
        val longNote = List(10_000) { index ->
            when (index % 5) {
                0 -> "word_$index"
                1 -> "alpha"
                2 -> "beta,"
                3 -> "gamma."
                else -> "delta\n"
            }
        }.joinToString(separator = " ")

        val expected = legacyRegexWordCount(longNote)
        assertEquals(NumberFormat.getInstance().format(10_000), expected)
        assertEquals(expected, NoteUtils.getWordCount(longNote))

        repeat(5) {
            legacyRegexWordCount(longNote)
            NoteUtils.getWordCount(longNote)
        }

        val iterations = 50
        val regexStart = System.nanoTime()
        repeat(iterations) {
            assertEquals(expected, legacyRegexWordCount(longNote))
        }
        val regexNanos = System.nanoTime() - regexStart

        val scanStart = System.nanoTime()
        repeat(iterations) {
            assertEquals(expected, NoteUtils.getWordCount(longNote))
        }
        val scanNanos = System.nanoTime() - scanStart

        println(
            "NoteUtils.getWordCount 10k-word x$iterations: " +
                "regex=${regexNanos / 1_000_000.0}ms, scan=${scanNanos / 1_000_000.0}ms"
        )
        assertTrue(
            "Expected single-pass scan (${scanNanos}ns) to be faster than regex split (${regexNanos}ns)",
            scanNanos < regexNanos
        )
    }

    private fun legacyRegexWordCount(content: String): String {
        val words = content.trim().split(Regex("([\\W]+)")).count { it.isNotEmpty() }
        return NumberFormat.getInstance().format(words.toLong())
    }
}
