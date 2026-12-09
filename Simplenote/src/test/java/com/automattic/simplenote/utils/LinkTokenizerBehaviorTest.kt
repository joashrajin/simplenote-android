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
}
