package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkTokenizerBehaviorTest {
    private val tokenizer = LinkTokenizer()

    @Test
    fun findTokenStartReturnsIndexAfterNearestOpeningBracket() {
        assertEquals(7, tokenizer.findTokenStart("hello [note", 11))
    }

    @Test
    fun findTokenStartReturnsCursorWhenNoOpeningBracketPrecedesIt() {
        assertEquals(5, tokenizer.findTokenStart("hello", 5))
        assertEquals(0, tokenizer.findTokenStart("[note", 0))
    }

    @Test
    fun findTokenEndReturnsClosingBracketIndexWhenPresent() {
        assertEquals(11, tokenizer.findTokenEnd("hello [note] end", 7))
    }

    @Test
    fun findTokenEndReturnsLengthWhenNoClosingBracketFollowsCursor() {
        assertEquals(11, tokenizer.findTokenEnd("hello [note", 7))
    }

    @Test
    fun findTokenStartStopsAtNewline() {
        val text = "hello [note\nnext line"
        assertEquals(text.length, tokenizer.findTokenStart(text, text.length))
        assertEquals(12, tokenizer.findTokenStart(text, 12))
    }

    @Test
    fun findTokenStartStopsAtCarriageReturn() {
        val text = "hello [note\r\nnext"
        assertEquals(text.length, tokenizer.findTokenStart(text, text.length))
    }

    @Test
    fun findTokenStartStopsAtClosingBracket() {
        val text = "hello [note] next"
        assertEquals(text.length, tokenizer.findTokenStart(text, text.length))
    }

    @Test
    fun findTokenStartStopsAfterCompletedMarkdownLink() {
        val text = "[Doc](simplenote://note/abc) following text"
        assertEquals(text.length, tokenizer.findTokenStart(text, text.length))
    }

    @Test
    fun findTokenStartStopsAfterChecklistItem() {
        val unchecked = "- [ ] Buy milk"
        val checked = "- [x] Ship release"
        assertEquals(unchecked.length, tokenizer.findTokenStart(unchecked, unchecked.length))
        assertEquals(checked.length, tokenizer.findTokenStart(checked, checked.length))
    }

    @Test
    fun findTokenStartIgnoresEscapedOpeningBracket() {
        val escaped = "literal \\[note"
        assertEquals(escaped.length, tokenizer.findTokenStart(escaped, escaped.length))

        val doubleEscaped = "literal \\\\[note"
        assertEquals(11, tokenizer.findTokenStart(doubleEscaped, doubleEscaped.length))
    }

    @Test
    fun findTokenStartFindsActiveBracketOnCurrentLineAfterEarlierBracket() {
        val text = "[earlier\nNext up: [Proj"
        assertEquals(19, tokenizer.findTokenStart(text, text.length))
    }

    @Test
    fun findTokenEndStopsAtNewlineBeforeLaterClosingBracket() {
        val text = "hello [note\nnext] line"
        assertEquals(11, tokenizer.findTokenEnd(text, 7))
    }
}
