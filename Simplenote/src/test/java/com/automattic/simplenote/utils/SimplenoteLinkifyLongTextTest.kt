package com.automattic.simplenote.utils

import android.app.Application
import android.text.SpannableString
import android.text.style.URLSpan
import android.text.util.Linkify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/** Phone numbers are looked for in parts of the text, which must not change what is found. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [27, 35])
class SimplenoteLinkifyLongTextTest {
    @Test
    fun aLongTextGetsTheLinksAndroidFindsInAllOfIt() {
        var phones = 0
        repeat(150) { seed ->
            val text = randomText(Random(seed), length = 3_000)
            val expected = androidLinks(text)
            phones += expected.count { it.url.startsWith("tel:") }
            assertEquals("seed $seed", expected, SimplenoteLinkify.computeLinks(text, MASK))
        }
        assertTrue("$phones phone numbers", phones > 500)
    }

    @Test
    fun aNumberIsFoundWhereverAPartCouldEnd() {
        for (before in 470..520) {
            for (filler in listOf("a".repeat(before - 1) + " ", "a b ".repeat(before).take(before - 1) + "\n")) {
                val text = filler + "555-123-4567 ext 12 and 555 987 6543\n" + "word ".repeat(200)
                assertEquals("after $before", androidLinks(text), SimplenoteLinkify.computeLinks(text, MASK))
            }
        }
    }

    @Test
    fun aPartStaysShortWhateverTheTextIsLike() {
        val digits = Random(1)
        val lines = buildString { while (length < 100_000) append(digits.nextInt(100_000)).append(" ab 12\n") }
        assertTrue(longestPart(lines) < 600)
        assertTrue(longestPart("some words ".repeat(10_000)) < 600)
        assertTrue(longestPart("12 345 ".repeat(20_000)) <= 4_010)
        assertTrue(longestPart("1a".repeat(50_000)) <= 8_000)
    }

    private fun longestPart(text: String): Int {
        var start = 0
        var longest = 0
        while (start < text.length) {
            val end = SimplenoteLinkify.phonePartEnd(text, start)
            longest = maxOf(longest, end - start)
            start = end
        }
        return longest
    }

    private fun androidLinks(text: String): List<SimplenoteLinkify.LinkMatch> {
        val spannable = SpannableString(text)
        Linkify.addLinks(spannable, MASK)
        Linkify.addLinks(spannable, SimplenoteLinkify.SIMPLENOTE_LINK_PATTERN, SimplenoteLinkify.SIMPLENOTE_SCHEME)
        return spannable.getSpans(0, spannable.length, URLSpan::class.java)
            .map { SimplenoteLinkify.LinkMatch(spannable.getSpanStart(it), spannable.getSpanEnd(it), it.url) }
            .sortedWith(compareBy({ it.start }, { it.end }, { it.url }))
    }

    private fun randomText(random: Random, length: Int) = buildString {
        while (this.length < length) {
            append(PIECES.random(random).map { if (it == '#') random.nextInt(10).digitToChar() else it }.joinToString(""))
            append(SEPARATORS.random(random))
        }
    }

    private companion object {
        // Robolectric has no WebView, which looks for the addresses before Android 9.
        const val MASK = Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES or Linkify.PHONE_NUMBERS
        val SEPARATORS = listOf(" ", " ", " ", "\n", "\n", "\n\n", ", ", "\t", " / ", "(", ") ", ":", "-", ".")
        val PIECES = listOf(
            "word", "a", "ext", "x", "###-###-####", "(###) ###-####", "+1 ### ### ####", "+44 20 #### ####",
            "### ####", "### ### #### ext ##", "##", "####", "##:##", "##/##/####", "####-##-##", "############",
            "www.example.com/###-###-####", "https://example.com/?q=##########", "##########@example.com",
            "simplenote://note/###-###-####", "1.##", "tel ###.###.####", "é", "\uD83D\uDE00",
        )
    }
}
