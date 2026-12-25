package com.automattic.simplenote

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.FileUtils
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.text.ParseException

/**
 * Pins the importer's legacy pipeline against the repositories: construction through
 * [NotesRepository.noteForImport], every note of a JSON export built before the first save, tag
 * creation through [TagsRepository.saveTag] with rejected tags dropped from the note, exactly one
 * closing save per note, and the ImportException reasons.
 */
class ImporterTest {

    private val notesRepository = mock<NotesRepository>()
    private val tagsRepository = mock<TagsRepository>()
    private val importer = Importer(notesRepository, tagsRepository)

    @Test
    fun plaintextImportBuildsTheNoteAndSavesItOnce() {
        val note = noteWithTags()
        whenever(notesRepository.noteForImport("plain text")).thenReturn(note)

        importer.dispatchFileImport("txt", "plain text")

        inOrder(notesRepository) {
            verify(notesRepository).noteForImport("plain text")
            verify(notesRepository).saveImportedNote(note)
        }
        verify(note, never()).enableMarkdown()
        verifyNoInteractions(tagsRepository)
    }

    @Test
    fun markdownImportEnablesMarkdownBeforeTheSave() {
        val note = noteWithTags()
        whenever(notesRepository.noteForImport("# heading")).thenReturn(note)

        importer.dispatchFileImport("md", "# heading")

        inOrder(notesRepository, note) {
            verify(notesRepository).noteForImport("# heading")
            verify(note).enableMarkdown()
            verify(notesRepository).saveImportedNote(note)
        }
    }

    @Test
    fun jsonImportBuildsEveryNoteBeforeTheFirstSaveAndTrashesTrashedNotes() {
        val active1 = noteWithTags()
        val active2 = noteWithTags()
        val trashed = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(active1, active2, trashed)

        importer.dispatchFileImport(
            "json",
            """{"activeNotes":[{"content":"a"},{"content":"b"}],"trashedNotes":[{"content":"c"}]}"""
        )

        inOrder(notesRepository, trashed) {
            verify(notesRepository, times(3)).noteForImport(any<JSONObject>())
            verify(trashed).isDeleted = true
            verify(notesRepository).saveImportedNote(active1)
            verify(notesRepository).saveImportedNote(active2)
            verify(notesRepository).saveImportedNote(trashed)
        }
        verify(active1, never()).isDeleted = any()
        verify(active2, never()).isDeleted = any()
    }

    @Test
    fun jsonImportWithNeitherNotesArrayThrowsParseError() {
        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport("json", "{}")
        }

        assertEquals(Importer.FailureReason.ParseError, exception.reason)
        verifyNoInteractions(notesRepository)
        verifyNoInteractions(tagsRepository)
    }

    @Test
    fun jsonImportWithActiveNotesNotArrayThrowsParseError() {
        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport("json", """{"activeNotes":"not an array"}""")
        }

        assertEquals(Importer.FailureReason.ParseError, exception.reason)
        verifyNoInteractions(notesRepository)
        verifyNoInteractions(tagsRepository)
    }

    @Test
    fun jsonImportWithActiveNotesNotArrayAndValidTrashedNotesThrowsParseError() {
        val trashed = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(trashed)

        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport(
                "json",
                """{"activeNotes":"not an array","trashedNotes":[{"content":"a"}]}"""
            )
        }

        assertEquals(Importer.FailureReason.ParseError, exception.reason)
        verify(notesRepository, never()).saveImportedNote(any())
        verifyNoInteractions(tagsRepository)
    }

    @Test
    fun jsonImportWithTrashedNotesNotArrayThrowsParseError() {
        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport("json", """{"trashedNotes":123}""")
        }

        assertEquals(Importer.FailureReason.ParseError, exception.reason)
        verifyNoInteractions(notesRepository)
        verifyNoInteractions(tagsRepository)
    }

    @Test
    fun jsonImportWithTrashedNotesNotArrayAndValidActiveNotesThrowsParseError() {
        val active = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(active)

        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport(
                "json",
                """{"activeNotes":[{"content":"a"}],"trashedNotes":123}"""
            )
        }

        assertEquals(Importer.FailureReason.ParseError, exception.reason)
        verify(notesRepository, never()).saveImportedNote(any())
        verifyNoInteractions(tagsRepository)
    }

    @Test
    fun jsonImportWithOnlyActiveNotesSucceeds() {
        val active = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(active)

        importer.dispatchFileImport("json", """{"activeNotes":[{"content":"a"}]}""")

        verify(notesRepository).saveImportedNote(active)
    }

    @Test
    fun jsonImportWithOnlyTrashedNotesSucceeds() {
        val trashed = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(trashed)

        importer.dispatchFileImport("json", """{"trashedNotes":[{"content":"a"}]}""")

        verify(trashed).isDeleted = true
        verify(notesRepository).saveImportedNote(trashed)
    }

    @Test
    fun jsonImportCreatesTagsBeforeTheSaveAndDropsTheOnesTheBucketRejects() {
        val note = noteWithTags("good", "bad")
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(note)
        whenever(tagsRepository.saveTag("good")).thenReturn(true)
        whenever(tagsRepository.saveTag("bad")).thenReturn(false)

        importer.dispatchFileImport("json", """{"activeNotes":[{"content":"a","tags":["good","bad"]}]}""")

        inOrder(tagsRepository, notesRepository, note) {
            verify(tagsRepository).saveTag("good")
            verify(tagsRepository).saveTag("bad")
            verify(note).removeTag("bad")
            verify(notesRepository).saveImportedNote(note)
        }
        verify(note, never()).removeTag("good")
    }

    @Test
    fun anUnknownExportTypeThrowsWithoutTouchingTheRepositories() {
        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport("pdf", "whatever")
        }

        assertEquals(Importer.FailureReason.UnknownExportType, exception.reason)
        verifyNoInteractions(notesRepository, tagsRepository)
    }

    @Test
    fun aMissingFileTypeIsAnUnknownExportType() {
        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport(null, "whatever")
        }

        assertEquals(Importer.FailureReason.UnknownExportType, exception.reason)
        verifyNoInteractions(notesRepository, tagsRepository)
    }

    @Test
    fun malformedJsonThrowsParseErrorWithoutSaving() {
        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport("json", "not json at all")
        }

        assertEquals(Importer.FailureReason.ParseError, exception.reason)
        verify(notesRepository, never()).saveImportedNote(any())
    }

    @Test
    fun aJsonNoteThatFailsToParseAbortsTheImportBeforeAnySave() {
        val firstNote = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>()))
            .thenReturn(firstNote)
            .thenThrow(ParseException("bad date", 0))

        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport("json", """{"activeNotes":[{"content":"a"},{"content":"b"}]}""")
        }

        assertEquals(Importer.FailureReason.ParseError, exception.reason)
        verify(notesRepository, never()).saveImportedNote(any())
        verifyNoInteractions(tagsRepository)
    }

    @Test
    fun markdownExtensionAndUppercaseExtensionsRouteToMarkdownAndReturnCount() {
        listOf("markdown", "MD", "MARKDOWN").forEach { extension ->
            val note = noteWithTags()
            whenever(notesRepository.noteForImport("# title")).thenReturn(note)

            val count = importer.dispatchFileImport(extension, "# title")

            assertEquals(1, count)
            inOrder(notesRepository, note) {
                verify(notesRepository).noteForImport("# title")
                verify(note).enableMarkdown()
                verify(notesRepository).saveImportedNote(note)
            }
        }
    }

    @Test
    fun dispatchFileImportReturnsExactCountsForPlaintextAndJson() {
        val txtNote = noteWithTags()
        whenever(notesRepository.noteForImport("hello")).thenReturn(txtNote)
        assertEquals(1, importer.dispatchFileImport("TXT", "hello"))

        val active1 = noteWithTags()
        val active2 = noteWithTags()
        val trashed = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(active1, active2, trashed)

        val jsonCount = importer.dispatchFileImport(
            "JSON",
            """{"activeNotes":[{"content":"a"},{"content":"b"}],"trashedNotes":[{"content":"c"}]}""",
        )

        assertEquals(3, jsonCount)
    }

    @Test
    fun fromUriReturnsExactImportedNoteCount() {
        val context = mock<Context>()
        val uri = mock<Uri>()
        val active = noteWithTags()
        val trashed = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(active, trashed)

        Mockito.mockStatic(FileUtils::class.java).use { fileUtils ->
            Mockito.mockStatic(AnalyticsTracker::class.java).use {
                fileUtils.`when`<String?> { FileUtils.getFileExtension(context, uri) }.thenReturn("JSON")
                fileUtils.`when`<String> { FileUtils.readFile(context, uri) }.thenReturn(
                    """{"activeNotes":[{"content":"a"}],"trashedNotes":[{"content":"b"}]}"""
                )

                val count = Importer.fromUri(context, uri, notesRepository, tagsRepository)

                assertEquals(2, count)
            }
        }
    }

    @Test
    fun aFileTheProviderCallsTextImportsWhateverItsNameEndsIn() {
        listOf("Meeting v1.2", "notes.2024.01.15", "server.log", "README.text", "settings.json").forEach { name ->
            val note = noteWithTags()
            whenever(notesRepository.noteForImport("""{"a":1}""" + "\n")).thenReturn(note)

            assertEquals(name, 1, importFile(name, "text/plain", """{"a":1}"""))

            verify(notesRepository).saveImportedNote(note)
            verify(note, never()).enableMarkdown()
        }
    }

    @Test
    fun aNameDoesNotChangeAFileTheProviderCallsJsonOrMarkdown() {
        val exported = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(exported)
        assertEquals(1, importFile("backup.txt", "application/json", """{"activeNotes":[{"content":"a"}]}"""))
        verify(notesRepository).saveImportedNote(exported)

        val markdown = noteWithTags()
        whenever(notesRepository.noteForImport("# title\n")).thenReturn(markdown)
        assertEquals(1, importFile("readme.txt", "text/markdown", "# title"))
        verify(markdown).enableMarkdown()
    }

    @Test
    fun anExportTheProviderCallsTextIsReadAsAnExport() {
        val exported = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(exported)

        assertEquals(1, importFile("simplenote.json", "text/plain", """{"activeNotes":[{"content":"a"}]}"""))

        verify(notesRepository).saveImportedNote(exported)
    }

    private fun importFile(displayName: String, mimeType: String, content: String): Int {
        val cursor = mock<Cursor> {
            on { moveToFirst() } doReturn true
            on { getColumnIndex(OpenableColumns.DISPLAY_NAME) } doReturn 0
            on { getString(0) } doReturn displayName
        }
        val uri = mock<Uri>()
        val resolver = mock<ContentResolver> {
            on { query(eq(uri), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()) } doReturn cursor
            on { getType(uri) } doReturn mimeType
            on { openInputStream(uri) } doReturn content.byteInputStream()
        }
        val context = mock<Context> { on { contentResolver } doReturn resolver }
        val mimeTypes = mock<MimeTypeMap> {
            on { getExtensionFromMimeType("text/plain") } doReturn "txt"
            on { getExtensionFromMimeType("text/markdown") } doReturn "md"
            on { getExtensionFromMimeType("application/json") } doReturn "json"
        }
        return Mockito.mockStatic(MimeTypeMap::class.java).use { typeMap ->
            typeMap.`when`<MimeTypeMap> { MimeTypeMap.getSingleton() }.thenReturn(mimeTypes)
            Mockito.mockStatic(AnalyticsTracker::class.java).use {
                Importer.fromUri(context, uri, notesRepository, tagsRepository)
            }
        }
    }

    private fun noteWithTags(vararg tagNames: String): Note = mock {
        on { tags } doReturn tagNames.toList()
    }
}
