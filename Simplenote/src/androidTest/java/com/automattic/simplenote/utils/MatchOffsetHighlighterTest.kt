package com.automattic.simplenote.utils

import android.text.Spannable
import android.text.SpannableString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import org.hamcrest.CoreMatchers.`is`
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.arrayWithSize
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.charset.StandardCharsets

@RunWith(AndroidJUnit4::class)
@SmallTest
class MatchOffsetHighlighterTest {
    private val spanFactory = MatchOffsetHighlighter.SpanFactory { arrayOf(Any()) }

    // Uses the offsets from a SQLite fulltext offset function call to highlight text
    // matches are a set of 4 integers separated by a space. The integers are
    // 1. The column from the full text table
    // 2. The index of the term from the search
    // 3. The index of the start of the match
    // 4. The length of the match
    @Test
    fun testHighlightMatches() {
        // this represents 3 different matches, but only two of them for column 1 which is what
        // we're asking for
        val matches = "1 0 6 5 0 0 2 1 1 0 18 3"
        val text: Spannable = SpannableString("Lorem ipsum dolor sit amet")

        MatchOffsetHighlighter.highlightMatches(text, matches, text.toString(), 1, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertThat(spans, arrayWithSize(2))
        assertThat(text.getSpanStart(spans[0]), `is`(6))
        assertThat(text.getSpanEnd(spans[0]), `is`(11))
        assertThat(text.getSpanStart(spans[1]), `is`(18))
        assertThat(text.getSpanEnd(spans[1]), `is`(21))
    }

    @Test
    fun testMatchesWithHindiContent() {
        val matches = "1 0 0 2"
        val sourceText: Spannable = SpannableString("मुक्त ज्ञानकोसे")

        MatchOffsetHighlighter.highlightMatches(sourceText, matches, sourceText.toString(), 1, spanFactory)
        sourceText.getSpans(0, sourceText.length, Any::class.java)
    }

    @Test
    fun testHighlightingMultibyteMatches() {
        val seq = charArrayOf(
            'T', // 84
            'h', // 104
            'e', // 101
            ' ', // 32
            'E', // 69
            'n', // 110
            'd', // 100
            ' ', // 32
            '舒', // 8212
            ' ', // 32
            'D', // 68
            'o', // 111
            'o', // 111
            'r', // 114
            's', // 115
            '\n', // 10
            '\n', // 10
            '_', // 95
            'J', // 74
            'i', // 105
            'm', // 109
            ' ', // 32
            'M', // 77
            'o', // 111
            'r', // 114
            'r', // 114
            'i', // 105
            's', // 115
            'o', // 111
            'n', // 110
            '_', // 95
            ' ', // 32
            ' ', // 32
            '\n' // 10
        )

        val text = SpannableString(String(seq))
        val matches = "1 0 12 5 2 0 12 5"

        MatchOffsetHighlighter.highlightMatches(text, matches, text.toString(), 2, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertThat(spans, arrayWithSize(1))
        assertThat(text.toString().substring(text.getSpanStart(spans[0]), text.getSpanEnd(spans[0])), `is`("Doors"))
    }

    @Test
    fun testHighlightingMatchEndingInMultibyteCharacter() {
        val text = SpannableString("prefix café")

        MatchOffsetHighlighter.highlightMatches(text, "1 0 7 5", text.toString(), 1, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertThat(spans, arrayWithSize(1))
        assertThat(text.getSpanStart(spans[0]), `is`(7))
        assertThat(text.getSpanEnd(spans[0]), `is`(11))
    }

    @Test
    fun testHighlightingAsciiMatchAfterMultibytePrefix() {
        val text = SpannableString("ééééé tail")

        MatchOffsetHighlighter.highlightMatches(text, "1 0 11 4", text.toString(), 1, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertThat(spans, arrayWithSize(1))
        assertThat(text.getSpanStart(spans[0]), `is`(6))
        assertThat(text.getSpanEnd(spans[0]), `is`(10))
    }

    @Test
    fun testHighlightingAsciiMatchAfterAstralCharacter() {
        val text = SpannableString("😀 tail")

        MatchOffsetHighlighter.highlightMatches(text, "1 0 5 4", text.toString(), 1, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertThat(spans, arrayWithSize(1))
        assertThat(text.getSpanStart(spans[0]), `is`(3))
        assertThat(text.getSpanEnd(spans[0]), `is`(7))
    }

    @Test
    fun testHighlightingMultibyteMatchAfterCollapsedChecklist() {
        val plainText = "é\n- [ ] café"
        val text = SpannableString("é\n  café")

        MatchOffsetHighlighter.highlightMatches(text, "1 0 9 5", plainText, 1, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertThat(spans, arrayWithSize(1))
        assertThat(text.getSpanStart(spans[0]), `is`(4))
        assertThat(text.getSpanEnd(spans[0]), `is`(8))
    }

    @Test
    fun testCharacterLocationsForNavigationAfterUnicode() {
        val plainText = "é first 😀 second"
        val text = SpannableString(plainText)

        assertThat(MatchOffsetHighlighter.getCharacterLocation(text, plainText, 3), `is`(2))
        assertThat(MatchOffsetHighlighter.getCharacterLocation(text, plainText, 14), `is`(11))
    }

    @Test
    fun testCharacterLocationForNavigationAfterCollapsedChecklist() {
        val plainText = "é\n- [ ] café"
        val text = SpannableString("é\n  café")

        assertThat(MatchOffsetHighlighter.getCharacterLocation(text, plainText, 9), `is`(4))
    }

    @Test
    fun testMatchLocationAfterNoncanonicalCollapsedChecklists() {
        val indexedText = "é\n-          [ ] first\n-\t[x] target"
        val displayedText = SpannableString("é\n  first\n  target")
        val byteLocation = indexedText
            .substring(0, indexedText.indexOf("target"))
            .toByteArray(StandardCharsets.UTF_8)
            .size
        val matches = "1 0 $byteLocation 6"

        assertThat(
            MatchOffsetHighlighter.getCharacterLocation(displayedText, indexedText, byteLocation),
            `is`(displayedText.toString().indexOf("target"))
        )

        MatchOffsetHighlighter.highlightMatches(displayedText, matches, indexedText, 1, spanFactory)
        val spans = displayedText.getSpans(0, displayedText.length, Any::class.java)
        assertThat(spans, arrayWithSize(1))
        assertThat(displayedText.getSpanStart(spans[0]), `is`(displayedText.toString().indexOf("target")))
        assertThat(displayedText.getSpanEnd(spans[0]), `is`(displayedText.length))
    }

    @Test
    fun testFirstMatchLocationAfterCollapsedChecklist() {
        val plainText = "é\n- [ ] café"
        val text = SpannableString("é\n  café")

        assertThat(MatchOffsetHighlighter.getFirstMatchLocation(text, "1 0 9 5", plainText), `is`(4))
    }

    @Test
    fun testLegacyFirstMatchLocationWithUncollapsedChecklist() {
        val text = SpannableString("- [ ] café")

        assertThat(MatchOffsetHighlighter.getFirstMatchLocation(text, "1 0 6 5"), `is`(6))
    }

    @Test
    fun testCharacterLocationAtUnicodeAndChecklistEnd() {
        val unicodeText = SpannableString("café")
        assertThat(MatchOffsetHighlighter.getCharacterLocation(unicodeText, "café", 5), `is`(4))

        val plainText = "- [ ] é"
        val checklistText = SpannableString("  é")
        assertThat(MatchOffsetHighlighter.getCharacterLocation(checklistText, plainText, 8), `is`(3))
    }

    @Test
    fun testCharacterLocationOutsidePlainText() {
        val text = SpannableString("café")

        assertThat(MatchOffsetHighlighter.getCharacterLocation(text, "café", -1), `is`(0))
        assertThat(MatchOffsetHighlighter.getCharacterLocation(text, "café", 6), `is`(0))
        assertThat(MatchOffsetHighlighter.getCharacterLocation(text, "longer", 6), `is`(0))
    }

    @Test
    fun testOutOfBoundsOffset() {
        // start plus length exceeds bounds
        val text = SpannableString("short")
        var offset = MatchOffsetHighlighter.getByteOffset(text, 3, 5)
        assertThat(offset, `is`(0))

        // start exceeds string bounds
        offset = MatchOffsetHighlighter.getByteOffset(text, 10, 12)
        assertThat(offset, `is`(0))
    }
}
