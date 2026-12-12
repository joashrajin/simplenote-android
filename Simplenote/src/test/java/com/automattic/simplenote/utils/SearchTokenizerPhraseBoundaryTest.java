package com.automattic.simplenote.utils;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SearchTokenizerPhraseBoundaryTest {

    @Test
    public void testPhraseStartsAtCurrentTermWhenEarlierTermSharesTheLastCharacter() {
        assertEquals("note* \"e-mail*\"", new SearchTokenizer("note e-mail").toString());
    }

    @Test
    public void testPhraseStartsAtCurrentTermAfterAnUnrelatedTerm() {
        assertEquals("one* \"two-three*\"", new SearchTokenizer("one two-three").toString());
    }

    @Test
    public void testRepeatedCompoundTermsUseIndependentPhrases() {
        assertEquals("\"e-mail*\" \"e-mail*\"", new SearchTokenizer("e-mail e-mail").toString());
    }

    @Test
    public void testEarlierStrictTermDoesNotCaptureTheCompoundPhrase() {
        assertEquals("\"note\" \"e-mail*\"", new SearchTokenizer("\"note\" e-mail").toString());
    }

    @Test
    public void testFirstCompoundTermStillStartsThePhrase() {
        assertEquals("\"to-do*\"", new SearchTokenizer("to-do").toString());
    }
}
