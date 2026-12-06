package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.NumberFormat

class NoteUtilsWordCountTest {
    @Test
    fun wordCountDoesNotCountLeadingSeparatorAsAWord() {
        assertEquals(NumberFormat.getInstance().format(2), NoteUtils.getWordCount("# Heading\nbody"))
    }

    @Test
    fun wordCountPreservesExistingTokenRules() {
        assertEquals(NumberFormat.getInstance().format(4), NoteUtils.getWordCount("one, two-two 123"))
        assertEquals(NumberFormat.getInstance().format(0), NoteUtils.getWordCount("###"))
        assertEquals(NumberFormat.getInstance().format(0), NoteUtils.getWordCount(" \n\t"))
    }
}
