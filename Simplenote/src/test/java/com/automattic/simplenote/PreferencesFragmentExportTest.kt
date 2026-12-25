package com.automattic.simplenote

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.automattic.simplenote.models.Note
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import java.io.FileNotFoundException
import java.io.RandomAccessFile

class PreferencesFragmentExportTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val uri = mock<Uri>()
    private val descriptor = mock<ParcelFileDescriptor>()

    @Test
    fun opensWithTruncateWhenTheProviderSupportsIt() {
        val resolver = mock<ContentResolver> {
            on { openFileDescriptor(uri, "wt") } doReturn descriptor
        }

        assertSame(descriptor, NotesExport.openForOverwrite(resolver, uri))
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

            assertSame(descriptor, NotesExport.openForOverwrite(resolver, uri))
        }
    }

    @Test
    fun writeReturnsTotalCountOfActiveAndTrashedNotesWritten() {
        val file = tempFolder.newFile("export.json")
        RandomAccessFile(file, "rw").use { raf ->
            val pfd = mock<ParcelFileDescriptor> {
                on { fileDescriptor } doReturn raf.fd
            }
            val resolver = mock<ContentResolver> {
                on { openFileDescriptor(uri, "wt") } doReturn pfd
            }
            val notes = listOf(
                note("a1", "Active 1"),
                note("a2", "Active 2"),
                note("t1", "Trashed 1", deleted = true),
            )

            val count = NotesExport.write(resolver, uri, isUnsyncedNotes = false, notes = notes)

            assertEquals(3, count)
        }

        val json = JSONObject(file.readText())
        assertEquals(2, json.getJSONArray("activeNotes").length())
        assertEquals(1, json.getJSONArray("trashedNotes").length())
    }

    @Test
    fun writeUnsyncedOnlyCountsNewAndModifiedNotes() {
        val file = tempFolder.newFile("unsynced.json")
        RandomAccessFile(file, "rw").use { raf ->
            val pfd = mock<ParcelFileDescriptor> {
                on { fileDescriptor } doReturn raf.fd
            }
            val resolver = mock<ContentResolver> {
                on { openFileDescriptor(uri, "wt") } doReturn pfd
            }
            val notes = listOf(
                note("new", "New", isNew = true),
                note("mod", "Modified", modified = true, deleted = true),
                note("synced", "Synced"),
            )

            val count = NotesExport.write(resolver, uri, isUnsyncedNotes = true, notes = notes)

            assertEquals(2, count)
        }

        val json = JSONObject(file.readText())
        assertEquals(1, json.getJSONArray("activeNotes").length())
        assertEquals(1, json.getJSONArray("trashedNotes").length())
    }

    @Test
    fun writeReturnsNullWhenProviderReturnsNoDescriptor() {
        val resolver = mock<ContentResolver> {
            on { openFileDescriptor(uri, "wt") } doReturn null
        }

        assertNull(NotesExport.write(resolver, uri, isUnsyncedNotes = false, notes = listOf(note("a", "A"))))
    }

    private fun note(
        id: String,
        content: String,
        deleted: Boolean = false,
        isNew: Boolean = false,
        modified: Boolean = false,
    ): Note = mock {
        on { simperiumKey } doReturn id
        on { this.content } doReturn content
        on { creationDateString } doReturn "2026-01-01T00:00:00Z"
        on { modificationDateString } doReturn "2026-01-01T00:00:00Z"
        on { isPinned } doReturn false
        on { isMarkdownEnabled } doReturn false
        on { tags } doReturn emptyList()
        on { publishedUrl } doReturn ""
        on { isDeleted } doReturn deleted
        on { this.isNew } doReturn isNew
        on { isModified } doReturn modified
    }
}
