package com.automattic.simplenote.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteListItemTest {
    @Test
    fun `only key title and preview are required and all other fields default`() {
        val item = NoteListItem("key", "Title", "Preview")

        assertEquals("key", item.simperiumKey)
        assertEquals("Title", item.title)
        assertEquals("Preview", item.contentPreview)
        assertNull(item.matchedTitle)
        assertNull(item.matchedContent)
        assertNull(item.matchOffsets)
        assertNull(item.creationDateMillis)
        assertNull(item.modificationDateMillis)
        assertFalse(item.hasMatchColumns)
        assertFalse(item.isPinned)
        assertFalse(item.isPublished)
        assertFalse(item.hasCollaborators)
        assertFalse(item.isDeleted)
        assertFalse(item.isMarkdownEnabled)
        assertFalse(item.isPreviewEnabled)
    }

    @Test
    fun `explicitly supplied optional values are kept unchanged`() {
        val item = NoteListItem(
            simperiumKey = "key",
            title = "Title",
            contentPreview = "Preview",
            matchedTitle = "Tit",
            matchedContent = "Prev",
            matchOffsets = "0,1",
            hasMatchColumns = true,
            creationDateMillis = 100L,
            modificationDateMillis = 200L,
            isPinned = true,
            isPublished = true,
            hasCollaborators = true,
            isDeleted = true,
            isMarkdownEnabled = true,
            isPreviewEnabled = true
        )

        assertEquals("Tit", item.matchedTitle)
        assertEquals("Prev", item.matchedContent)
        assertEquals("0,1", item.matchOffsets)
        assertTrue(item.hasMatchColumns)
        assertEquals(100L, item.creationDateMillis)
        assertEquals(200L, item.modificationDateMillis)
        assertTrue(item.isPinned)
        assertTrue(item.isPublished)
        assertTrue(item.hasCollaborators)
        assertTrue(item.isDeleted)
        assertTrue(item.isMarkdownEnabled)
        assertTrue(item.isPreviewEnabled)
    }

    @Test
    fun `copy replaces only the supplied fields`() {
        val original = NoteListItem("key", "Title", "Preview", isPinned = true, isMarkdownEnabled = true)

        val copy = original.copy(title = "New title")

        assertEquals("New title", copy.title)
        assertEquals("key", copy.simperiumKey)
        assertEquals("Preview", copy.contentPreview)
        assertTrue(copy.isPinned)
        assertTrue(copy.isMarkdownEnabled)
        assertNotEquals(original, copy)
    }

    @Test
    fun `equality and hashCode use every declared field`() {
        val item = NoteListItem(
            "key",
            "Title",
            "Preview",
            matchOffsets = "0,1",
            isPinned = true,
            isDeleted = true
        )

        assertEquals(item, item.copy())
        assertEquals(item.hashCode(), item.copy().hashCode())
        assertNotEquals(item, item.copy(simperiumKey = "other"))
        assertNotEquals(item, item.copy(matchOffsets = "2,3"))
        assertNotEquals(item, item.copy(modificationDateMillis = 1L))
        assertNotEquals(item, item.copy(isPinned = false))
        assertNotEquals(item, item.copy(isDeleted = false))
    }

    @Test
    fun `destructuring exposes key title and preview in declaration order`() {
        val (key, title, preview) = NoteListItem("key", "Title", "Preview")

        assertEquals("key", key)
        assertEquals("Title", title)
        assertEquals("Preview", preview)
    }
}
