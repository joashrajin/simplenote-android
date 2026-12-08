package com.automattic.simplenote.models

import com.simperium.client.Bucket
import com.simperium.client.Query
import com.simperium.client.Query.ComparisonType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class NoteCountIndexerTest {
    @Test
    fun indexQueriesNotesUsingTagNameInsteadOfEncodedSimperiumKey() {
        val notesBucket: Bucket<Note> = mock()
        val query: Query<Note> = mock()
        whenever(notesBucket.query()).thenReturn(query)
        whenever(query.where(any(), any(), any<Boolean>())).thenReturn(query)
        whenever(query.where(any(), any(), any<String>())).thenReturn(query)
        whenever(query.count()).thenReturn(4)

        val tag = object : Tag("work%2Dnotes") {
            override fun getName(): String = "Work-Notes"
        }

        val indexes = NoteCountIndexer(notesBucket).index(tag)

        verify(query).where(Note.DELETED_PROPERTY, ComparisonType.NOT_EQUAL_TO, true)
        verify(query).where(eq(Note.TAGS_PROPERTY), eq(ComparisonType.EQUAL_TO), eq("Work-Notes"))
        assertEquals(1, indexes.size)
        assertEquals(Tag.NOTE_COUNT_INDEX_NAME, indexes.single().name)
        assertEquals(4, indexes.single().value)
    }
}
