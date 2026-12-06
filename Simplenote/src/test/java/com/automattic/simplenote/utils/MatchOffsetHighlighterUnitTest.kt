package com.automattic.simplenote.utils

import android.app.Application
import android.text.Spannable
import android.text.SpannableString
import org.hamcrest.CoreMatchers.`is`
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.arrayWithSize
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MatchOffsetHighlighterUnitTest {

    private val spanFactory = MatchOffsetHighlighter.SpanFactory { arrayOf(Any()) }

    @Test
    fun testHighlightMatches() {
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
    fun testGetFirstMatchLocation() {
        val content = SpannableString("Lorem ipsum dolor sit amet")
        assertEquals(0, MatchOffsetHighlighter.getFirstMatchLocation(content, null))
        assertEquals(0, MatchOffsetHighlighter.getFirstMatchLocation(content, ""))

        val matches = "1 0 6 5"
        val location = MatchOffsetHighlighter.getFirstMatchLocation(content, matches)
        assertEquals(6, location)
    }

    @Test
    fun testOutOfBoundsOffset() {
        val text = SpannableString("short")
        val offset1 = MatchOffsetHighlighter.getByteOffset(text, 3, 5)
        assertThat(offset1, `is`(0))

        val offset2 = MatchOffsetHighlighter.getByteOffset(text, 10, 12)
        assertThat(offset2, `is`(0))
    }
}
