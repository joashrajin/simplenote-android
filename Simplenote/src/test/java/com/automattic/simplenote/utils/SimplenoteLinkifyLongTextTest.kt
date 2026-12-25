package com.automattic.simplenote.utils

import android.app.Application
import android.os.Build
import android.text.SpannableString
import android.text.style.URLSpan
import android.text.util.Linkify
import android.webkit.WebView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import kotlin.random.Random

/** Phone numbers and addresses are looked for in parts of the text, which must not change what is found. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [27, 35], shadows = [AddressFinder::class])
class SimplenoteLinkifyLongTextTest {
    // Before Android 9, the WebView app looks for the addresses, and Robolectric has none.
    private val mask = Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES or Linkify.PHONE_NUMBERS or
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Linkify.MAP_ADDRESSES else 0

    @Test
    fun aLongTextGetsTheLinksAndroidFindsInAllOfIt() {
        var phones = 0
        var addresses = 0
        repeat(150) { seed ->
            val text = randomText(Random(seed), length = 3_000)
            val expected = androidLinks(text)
            phones += expected.count { it.url.startsWith("tel:") }
            addresses += expected.count { it.url.startsWith("geo:") }
            assertEquals("seed $seed", expected, SimplenoteLinkify.computeLinks(text, mask))
        }
        assertTrue("$phones phone numbers", phones > 500)
        assertTrue("$addresses addresses", addresses > 300 || Build.VERSION.SDK_INT < Build.VERSION_CODES.P)
    }

    @Test
    fun aNumberIsFoundWhereverAPartCouldEnd() {
        for (before in 470..520) {
            for (filler in listOf("a".repeat(before - 1) + " ", "a b ".repeat(before).take(before - 1) + "\n")) {
                val text = filler + "555-123-4567 ext 12 and 555 987 6543\n" +
                    "1600 Amphitheatre Parkway,\nMountain View,\nCA 94043\n" + "word ".repeat(200)
                assertEquals("after $before", androidLinks(text), SimplenoteLinkify.computeLinks(text, mask))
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
            val end = SimplenoteLinkify.partEnd(text, start)
            longest = maxOf(longest, end - start)
            start = end
        }
        return longest
    }

    private fun androidLinks(text: String): List<SimplenoteLinkify.LinkMatch> {
        val spannable = SpannableString(text)
        Linkify.addLinks(spannable, mask)
        Linkify.addLinks(spannable, SimplenoteLinkify.SIMPLENOTE_LINK_PATTERN, SimplenoteLinkify.SIMPLENOTE_SCHEME)
        return spannable.getSpans(0, spannable.length, URLSpan::class.java)
            .map { SimplenoteLinkify.LinkMatch(spannable.getSpanStart(it), spannable.getSpanEnd(it), it.url) }
            .sortedWith(compareBy({ it.start }, { it.end }, { it.url }))
    }

    private fun randomText(random: Random, length: Int) = buildString {
        while (this.length < length) {
            PIECES.random(random).forEach { append(if (it == '#') random.nextInt(10).digitToChar() else it) }
            append(SEPARATORS.random(random))
        }
    }

    private companion object {
        val SEPARATORS = listOf(" ", " ", " ", "\n", "\n", "\n\n", ", ", "\t", " / ", "(", ") ", ":", "-", ".")
        val PIECES = listOf(
            "word", "a", "ext", "x", "###-###-####", "(###) ###-####", "+1 ### ### ####", "+44 20 #### ####",
            "### ####", "### ### #### ext ##", "##", "####", "##:##", "##/##/####", "####-##-##", "############",
            "www.example.com/###-###-####", "https://example.com/?q=##########", "##########@example.com",
            "simplenote://note/###-###-####", "1.##", "tel ###.###.####",
            "1600 Amphitheatre Parkway, Mountain View, CA 94043", "## Main Street\nSpringfield, IL 62701",
            "### Old Mill Road\nApt ##\nSan Francisco\nCA 94107", "# One Way Street", "Ave", "CA 94110",
            "é", "\uD83D\uDE00",
        )
    }
}

/** Robolectric's WebView finds no addresses. This runs Android's own search, a class of its own since Android 9. */
@Implements(WebView::class)
class AddressFinder {
    companion object {
        @JvmStatic
        @Implementation
        fun findAddress(text: String): String? = Class.forName("android.webkit.FindAddress")
            .getDeclaredMethod("findAddress", String::class.java)
            .apply { isAccessible = true }
            .invoke(null, text) as String?
    }
}
