package com.automattic.simplenote.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class NoteTagCaseTest {
    @Test
    fun tagStringDeduplicationIsIndependentOfDefaultLocale() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val note = Note("test")
            note.setTagString("title TITLE")

            assertEquals(listOf("title"), note.tags)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun tagLookupIsIndependentOfDefaultLocale() {
        val note = Note("test")
        note.tags = listOf("title")

        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))

            assertTrue(note.hasTag("TITLE"))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}
