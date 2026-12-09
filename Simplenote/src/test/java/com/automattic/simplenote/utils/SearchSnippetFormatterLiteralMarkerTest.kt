package com.automattic.simplenote.utils

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SearchSnippetFormatterLiteralMarkerTest {
    @Test
    fun trailingLiteralOpeningMarkerIsPreservedAfterGeneratedMatch() {
        val highlight = Any()
        val snippet = "<match>needle</match> prefix <match> suffix"

        val formatted = SearchSnippetFormatter.formatString(
            null,
            snippet,
            { arrayOf(highlight) },
            0
        )

        assertEquals("needle prefix <match> suffix", formatted.toString())
        assertEquals(0, formatted.getSpanStart(highlight))
        assertEquals(6, formatted.getSpanEnd(highlight))
    }

    @Test
    fun balancedMatchMarkersStillHighlightContent() {
        val highlight = Any()

        val formatted = SearchSnippetFormatter.formatString(
            null,
            "prefix <match>needle</match> suffix",
            { arrayOf(highlight) },
            0
        )

        assertEquals("prefix needle suffix", formatted.toString())
        assertEquals(7, formatted.getSpanStart(highlight))
        assertEquals(13, formatted.getSpanEnd(highlight))
    }
}
