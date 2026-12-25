package com.automattic.simplenote.utils

import android.app.Application
import android.text.SpannableString
import com.simperium.android.SearchStatements
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MatchOffsetHighlighterTest {
    private val spanFactory = MatchOffsetHighlighter.SpanFactory { arrayOf(Any()) }

    // "1 0 7 16" cut after its "1" is still four numbers, and would mark one letter.
    @Test
    fun theLastGroupOfOffsetsThatASearchCutIsNotMarked() {
        val text = SpannableString("needle haystack")
        val others = "0 0 0 6 ".repeat(SearchStatements.MAX_MATCH_CHARS / 8 - 1)
        val cut = (others + "1 0 7 1").padStart(SearchStatements.MAX_MATCH_CHARS)

        MatchOffsetHighlighter.highlightMatches(text, cut, text.toString(), 1, spanFactory)
        assertEquals(0, text.getSpans(0, text.length, Any::class.java).size)

        MatchOffsetHighlighter.highlightMatches(text, "1 0 7 8", text.toString(), 1, spanFactory)
        assertEquals(1, text.getSpans(0, text.length, Any::class.java).size)
    }

    @Test
    fun highlightingMatchEndingInMultibyteCharacter() {
        val text = SpannableString("prefix café")

        MatchOffsetHighlighter.highlightMatches(text, "1 0 7 5", text.toString(), 1, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertEquals(1, spans.size)
        assertEquals(7, text.getSpanStart(spans[0]))
        assertEquals(11, text.getSpanEnd(spans[0]))
    }

    @Test
    fun highlightingAsciiMatchAfterMultibytePrefix() {
        val text = SpannableString("ééééé tail")

        MatchOffsetHighlighter.highlightMatches(text, "1 0 11 4", text.toString(), 1, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertEquals(1, spans.size)
        assertEquals(6, text.getSpanStart(spans[0]))
        assertEquals(10, text.getSpanEnd(spans[0]))
    }

    @Test
    fun highlightingAsciiMatchAfterAstralCharacter() {
        val text = SpannableString("😀 tail")

        MatchOffsetHighlighter.highlightMatches(text, "1 0 5 4", text.toString(), 1, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertEquals(1, spans.size)
        assertEquals(3, text.getSpanStart(spans[0]))
        assertEquals(7, text.getSpanEnd(spans[0]))
    }

    @Test
    fun highlightingMultibyteMatchAfterCollapsedChecklist() {
        val plainText = "é\n- [ ] café"
        val text = SpannableString("é\n\u00a0 café")

        MatchOffsetHighlighter.highlightMatches(text, "1 0 9 5", plainText, 1, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertEquals(1, spans.size)
        assertEquals(4, text.getSpanStart(spans[0]))
        assertEquals(8, text.getSpanEnd(spans[0]))
    }

    @Test
    fun aPartialMatchHighlightsNothingAndDoesNotThrow() {
        val text = SpannableString("hello world")

        MatchOffsetHighlighter.highlightMatches(text, "0 0 5", text.toString(), 0, spanFactory)

        assertEquals(0, text.getSpans(0, text.length, Any::class.java).size)
    }

    @Test
    fun aPartialGroupAfterAWholeMatchHighlightsTheWholeOne() {
        val text = SpannableString("hello world")

        MatchOffsetHighlighter.highlightMatches(text, "0 0 6 5 0 0", text.toString(), 0, spanFactory)
        val spans = text.getSpans(0, text.length, Any::class.java)

        assertEquals(1, spans.size)
        assertEquals(6, text.getSpanStart(spans[0]))
        assertEquals(11, text.getSpanEnd(spans[0]))
    }

    @Test
    fun aMatchThatIsNotNumbersHighlightsNothingAndDoesNotThrow() {
        val text = SpannableString("hello world")

        MatchOffsetHighlighter.highlightMatches(text, "0 0 x 5", text.toString(), 0, spanFactory)

        assertEquals(0, text.getSpans(0, text.length, Any::class.java).size)
    }

    @Test
    fun outOfBoundsOffsetReturnsZero() {
        val text = SpannableString("hello")

        assertEquals(0, MatchOffsetHighlighter.getByteOffset(text, 100, 105))
        assertEquals(0, MatchOffsetHighlighter.getByteOffset(text, 3, 1))
    }
}
