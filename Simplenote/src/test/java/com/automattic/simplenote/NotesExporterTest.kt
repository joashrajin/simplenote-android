package com.automattic.simplenote

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.automattic.simplenote.models.Note
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import java.io.FileNotFoundException

class NotesExporterTest {
    private val uri = mock<Uri>()
    private val descriptor = mock<ParcelFileDescriptor>()

    @Test
    fun opensWithTruncateWhenTheProviderSupportsIt() {
        val resolver = mock<ContentResolver> {
            on { openFileDescriptor(uri, "wt") } doReturn descriptor
        }

        assertSame(descriptor, NotesExporter.openForOverwrite(resolver, uri))
        verify(resolver, never()).openFileDescriptor(uri, "w")
    }

    @Test
    fun fallsBackToWriteWhenTheProviderRejectsTruncate() {
        listOf(
            FileNotFoundException("wt"),
            IllegalArgumentException("wt"),
            UnsupportedOperationException("wt"),
        ).forEach { rejection ->
            val resolver = mock<ContentResolver> {
                on { openFileDescriptor(uri, "wt") } doThrow rejection
                on { openFileDescriptor(uri, "w") } doReturn descriptor
            }

            assertSame(descriptor, NotesExporter.openForOverwrite(resolver, uri))
        }
    }

    @Test
    fun activeNoteCarriesEveryKeyWithTagsSortedIgnoringCase() {
        val active = note("a", "Alpha", tags = listOf("b", "C", "A"), pinned = true, markdown = true, url = "https://x")

        val export = JSONObject(NotesExporter.toJson(listOf(active), unsyncedOnly = false))

        val activeJson = export.getJSONArray("activeNotes").getJSONObject(0)
        assertEquals("a", activeJson.getString("id"))
        assertEquals("Alpha", activeJson.getString("content"))
        assertEquals("created-a", activeJson.getString("creationDate"))
        assertEquals("modified-a", activeJson.getString("lastModified"))
        assertTrue(activeJson.getBoolean("pinned"))
        assertTrue(activeJson.getBoolean("markdown"))
        assertEquals(listOf("A", "b", "C"), activeJson.getJSONArray("tags").strings())
        assertEquals("https://x", activeJson.getString("publicURL"))
        assertEquals(0, export.getJSONArray("trashedNotes").length())
    }

    @Test
    fun optionalKeysAreLeftOutWhenUnset() {
        val plain = note("p", "Plain")

        val export = JSONObject(NotesExporter.toJson(listOf(plain), unsyncedOnly = false))

        assertEquals(
            setOf("id", "content", "creationDate", "lastModified"),
            export.getJSONArray("activeNotes").getJSONObject(0).keys().asSequence().toSet(),
        )
    }

    @Test
    fun trashedNotesGoToTheirOwnArray() {
        val notes = listOf(note("a", "Active"), note("t", "Trashed", deleted = true))

        val export = JSONObject(NotesExporter.toJson(notes, unsyncedOnly = false))

        assertEquals(listOf("a"), export.getJSONArray("activeNotes").ids())
        assertEquals(listOf("t"), export.getJSONArray("trashedNotes").ids())
    }

    @Test
    fun slashesAreWrittenUnescaped() {
        val note = note("s", "</b> a/b", url = "https://simplenote.com/p/abc")

        val json = NotesExporter.toJson(listOf(note), unsyncedOnly = false)

        assertFalse(json.contains("\\/"))
        assertTrue(json.contains("\"</b> a/b\""))
        assertTrue(json.contains("\"https://simplenote.com/p/abc\""))
        assertEquals("</b> a/b", JSONObject(json).getJSONArray("activeNotes").getJSONObject(0).getString("content"))
    }

    @Test
    fun outputIsIndentedByTwoSpaces() {
        val json = NotesExporter.toJson(emptyList(), unsyncedOnly = false)

        assertEquals(JSONObject(json).toString(2), json)
        assertEquals(listOf("activeNotes", "trashedNotes"), JSONObject(json).keys().asSequence().sorted().toList())
    }

    @Test
    fun unsyncedExportKeepsOnlyNewAndModifiedNotes() {
        val notes = listOf(
            note("new", "New", isNew = true),
            note("modified", "Modified", modified = true),
            note("synced", "Synced"),
            note("trashedModified", "Trashed modified", deleted = true, modified = true),
            note("trashedSynced", "Trashed synced", deleted = true),
        )

        val export = JSONObject(NotesExporter.toJson(notes, unsyncedOnly = true))

        assertEquals(listOf("new", "modified"), export.getJSONArray("activeNotes").ids())
        assertEquals(listOf("trashedModified"), export.getJSONArray("trashedNotes").ids())
    }

    @Test
    fun fullExportKeepsSyncedNotes() {
        val notes = listOf(note("new", "New", isNew = true), note("synced", "Synced"))

        val export = JSONObject(NotesExporter.toJson(notes, unsyncedOnly = false))

        assertEquals(listOf("new", "synced"), export.getJSONArray("activeNotes").ids())
    }

    @Test
    fun writeReturnsFalseWhenTheProviderOpensNothing() {
        val resolver = mock<ContentResolver> {
            on { openFileDescriptor(any(), any()) } doReturn null
        }

        assertFalse(NotesExporter.write(resolver, uri, listOf(note("a", "Alpha")), unsyncedOnly = false))
    }

    @Test
    fun writeReturnsFalseInsteadOfThrowing() {
        val resolver = mock<ContentResolver> {
            on { openFileDescriptor(any(), any()) } doThrow SecurityException("denied")
        }

        assertFalse(NotesExporter.write(resolver, uri, listOf(note("a", "Alpha")), unsyncedOnly = false))
    }

    private fun JSONArray.ids() = (0 until length()).map { getJSONObject(it).getString("id") }

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    private fun note(
        key: String,
        content: String,
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
        markdown: Boolean = false,
        url: String = "",
        deleted: Boolean = false,
        isNew: Boolean = false,
        modified: Boolean = false,
    ): Note = mock {
        on { simperiumKey } doReturn key
        on { this.content } doReturn content
        on { creationDateString } doReturn "created-$key"
        on { modificationDateString } doReturn "modified-$key"
        on { isPinned } doReturn pinned
        on { isMarkdownEnabled } doReturn markdown
        on { this.tags } doReturn ArrayList(tags)
        on { publishedUrl } doReturn url
        on { isDeleted } doReturn deleted
        on { this.isNew } doReturn isNew
        on { isModified } doReturn modified
    }
}
