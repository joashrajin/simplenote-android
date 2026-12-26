package com.automattic.simplenote.utils

import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.style.BackgroundColorSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class FindHighlightsTest {
    private val factory = MatchOffsetHighlighter.SpanFactory { arrayOf(BackgroundColorSpan(Color.YELLOW)) }
    private val text = SpannableStringBuilder("a ".repeat(MATCHES))
    private val matches = List(MATCHES) { (it * 2)..(it * 2) }
    private val highlights = FindHighlights()

    @Test
    fun manyHighlightsAreRemovedABatchAtATimeFromTheEnd() {
        show(matches)
        assertEquals(MATCHES, starts().size)

        highlights.clear()

        val left = starts()
        assertEquals(MATCHES - MatchOffsetHighlighter.SPAN_BATCH_SIZE, left.size)
        assertEquals(left.indices.map { it * 2 }, left)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(starts().isEmpty())
    }

    @Test
    fun aNewSearchRemovesTheOldHighlightsABatchAtATime() {
        show(matches)

        highlights.show(text, emptyList(), 0, factory, factory)

        assertEquals(MATCHES - MatchOffsetHighlighter.SPAN_BATCH_SIZE, starts().size)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(starts().isEmpty())
    }

    private fun show(found: List<IntRange>) {
        highlights.show(text, found, 0, factory, factory)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun starts() =
        text.getSpans(0, text.length, BackgroundColorSpan::class.java).map { text.getSpanStart(it) }.sorted()

    private companion object {
        const val MATCHES = 1_000
    }
}
