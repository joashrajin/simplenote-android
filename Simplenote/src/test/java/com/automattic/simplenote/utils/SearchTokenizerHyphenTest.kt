package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchTokenizerHyphenTest {

    @Test
    fun testMultipleHyphensUseSinglePhrase() {
        assertEquals("\"state-of-the-art*\"", SearchTokenizer("state-of-the-art").toString())
    }

    @Test
    fun testNumericMultipleHyphensUseSinglePhrase() {
        assertEquals("\"2026-08-14*\"", SearchTokenizer("2026-08-14").toString())
    }

    @Test
    fun testPhraseStateResetsBetweenTerms() {
        assertEquals("\"a-b-c*\" \"d-e-f*\"", SearchTokenizer("a-b-c d-e-f").toString())
    }

    @Test
    fun testSingleHyphenRetainsPhraseQuery() {
        assertEquals("\"16-3*\"", SearchTokenizer("16-3").toString())
    }

    @Test
    fun testLeadingHyphenRetainsExclusion() {
        assertEquals("16* -3*", SearchTokenizer("16 -3").toString())
    }

    @Test
    fun testQuotedMultipleHyphensRemainUnchanged() {
        assertEquals("\"state-of-the-art\"", SearchTokenizer("\"state-of-the-art\"").toString())
    }

    @Test
    fun testConsecutiveHyphensUseSinglePhrase() {
        assertEquals("\"a--b*\"", SearchTokenizer("a--b").toString())
    }

    @Test
    fun testTrailingHyphenRetainsPhraseQuery() {
        assertEquals("\"a-*\"", SearchTokenizer("a-").toString())
    }
}
