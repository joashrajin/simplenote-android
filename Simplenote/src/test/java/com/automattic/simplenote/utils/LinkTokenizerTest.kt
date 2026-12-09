package com.automattic.simplenote.utils

import android.app.Application
import android.text.NoCopySpan
import android.text.SpannableString
import android.text.Spanned
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LinkTokenizerTest {
    private val tokenizer = LinkTokenizer()

    @Test
    fun terminateTokenEscapesMarkdownLabelBrackets() {
        assertEquals(
            "safe\\](https://evil.example)\\[spoof]",
            tokenizer.terminateToken("safe](https://evil.example)[spoof").toString()
        )
    }

    @Test
    fun terminateTokenEscapesBackslashes() {
        assertEquals("Back\\\\slash]", tokenizer.terminateToken("Back\\slash").toString())
    }

    @Test
    fun terminateTokenPreservesPlainTitle() {
        assertEquals("Roadmap]", tokenizer.terminateToken("Roadmap").toString())
    }

    @Test
    fun terminateTokenPreservesNullAndEmptyTitles() {
        assertEquals("null]", tokenizer.terminateToken(null))
        assertEquals("]", tokenizer.terminateToken(""))
    }

    @Test
    fun terminateTokenPreservesSpansBeforeClosingBracket() {
        val span = NoCopySpan.Concrete()
        val title = SpannableString("A]B")
        title.setSpan(span, 0, title.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)

        val token = tokenizer.terminateToken(title) as SpannableString

        assertEquals("A\\]B]", token.toString())
        assertEquals(0, token.getSpanStart(span))
        assertEquals(token.length - 1, token.getSpanEnd(span))
        assertEquals(Spanned.SPAN_INCLUSIVE_INCLUSIVE, token.getSpanFlags(span))
    }
}
