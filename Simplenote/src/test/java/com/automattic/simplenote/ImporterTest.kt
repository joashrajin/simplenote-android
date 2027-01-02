package com.automattic.simplenote

import android.app.Application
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.io.StringReader

/**
 * Pins the importer's pipeline against the repositories: construction through
 * [NotesRepository.noteForImport], atomic two-pass validation before the first save, tag
 * creation through [TagsRepository.saveTag] with rejected tags dropped from the note, exactly one
 * closing save per note, and the ImportException reasons.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ImporterTest {
    @get:Rule
    val folder = TemporaryFolder()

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
    fun jsonImportStreamsNotesOneAtATimeAndTrashesTrashedNotes() {
        val active1 = noteWithTags()
        val active2 = noteWithTags()
        val trashed = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(active1, active2, trashed)

        importer.dispatchFileImport(
            "json",
            """{"activeNotes":[{"content":"a"},{"content":"b"}],"trashedNotes":[{"content":"c"}]}"""
        )

        inOrder(notesRepository, trashed) {
            verify(notesRepository).noteForImport(any<JSONObject>())
            verify(notesRepository).saveImportedNote(active1)
            verify(notesRepository).noteForImport(any<JSONObject>())
            verify(notesRepository).saveImportedNote(active2)
            verify(notesRepository).noteForImport(any<JSONObject>())
            verify(trashed).isDeleted = true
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
        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport(
                "json",
                """{"activeNotes":[{"content":"a"},{"content":"b","creationDate":"not-a-date"}]}"""
            )
        }

        assertEquals(Importer.FailureReason.ParseError, exception.reason)
        verifyNoInteractions(notesRepository)
        verifyNoInteractions(tagsRepository)
    }

    @Test
    fun jsonImportWithTrashedNotesBeforeActiveNotesSucceeds() {
        val trashed = noteWithTags()
        val active = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(trashed, active)

        val count = importer.dispatchFileImport(
            "json",
            """{"trashedNotes":[{"content":"trash"}],"activeNotes":[{"content":"keep"}]}"""
        )

        assertEquals(2, count)
        verify(trashed).isDeleted = true
        verify(active, never()).isDeleted = any()
        verify(notesRepository).saveImportedNote(trashed)
        verify(notesRepository).saveImportedNote(active)
    }

    @Test
    fun jsonImportIgnoresUnknownRootAndNoteKeys() {
        val active = noteWithTags()
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(active)

        val count = importer.dispatchFileImport(
            "json",
            """{"version":2,"meta":{"nested":[1,true,null]},"activeNotes":[{"content":"a","extra":{"k":"v"}}]}"""
        )

        assertEquals(1, count)
        verify(notesRepository).saveImportedNote(active)
    }

    @Test
    fun jsonImportWithEmptyArraysReturnsZero() {
        val count = importer.dispatchFileImport("json", """{"activeNotes":[],"trashedNotes":[]}""")

        assertEquals(0, count)
        verifyNoInteractions(notesRepository, tagsRepository)
    }

    @Test
    fun jsonImportWithNonObjectArrayEntryAbortsBeforeAnySave() {
        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport("json", """{"activeNotes":[{"content":"a"},"not-an-object"]}""")
        }

        assertEquals(Importer.FailureReason.ParseError, exception.reason)
        verifyNoInteractions(notesRepository, tagsRepository)
    }

    @Test
    fun jsonImportWithInvalidLastModifiedOrTagsAbortsBeforeAnySave() {
        val badLastModified = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport(
                "json",
                """{"activeNotes":[{"content":"a"},{"content":"b","lastModified":"bad-date"}]}"""
            )
        }
        assertEquals(Importer.FailureReason.ParseError, badLastModified.reason)

        val badTags = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport(
                "json",
                """{"activeNotes":[{"content":"a"},{"content":"b","tags":"not-an-array"}]}"""
            )
        }
        assertEquals(Importer.FailureReason.ParseError, badTags.reason)
        verifyNoInteractions(notesRepository, tagsRepository)
    }

    @Test
    fun truncatedJsonThrowsParseErrorAndFallsBackForPlainTextProvider() {
        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.dispatchFileImport("json", """{"activeNotes":[{"content":"a"}""")
        }
        assertEquals(Importer.FailureReason.ParseError, exception.reason)

        val note = noteWithTags()
        whenever(notesRepository.noteForImport("""{"activeNotes":[""" + "\n")).thenReturn(note)
        assertEquals(1, importFile("notes.json", "text/plain", """{"activeNotes":["""))
        verify(notesRepository).saveImportedNote(note)
    }

    @Test
    fun jsonImportMapsSecondPassOpenFailureToFileError() {
        var opens = 0
        val exception = assertThrows(Importer.ImportException::class.java) {
            importer.importJsonStream {
                if (++opens == 1) {
                    StringReader("""{"activeNotes":[{"content":"a"}]}""")
                } else {
                    throw IOException("cannot reopen stream")
                }
            }
        }

        assertEquals(Importer.FailureReason.FileError, exception.reason)
        verifyNoInteractions(notesRepository, tagsRepository)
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
        val context = mock<Context> { on { cacheDir } doReturn folder.root }
        val uri = mock<Uri>()
        val active = noteWithTags()
        val trashed = noteWithTags()
        val json = """{"activeNotes":[{"content":"a"}],"trashedNotes":[{"content":"b"}]}"""
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(active, trashed)

        Mockito.mockStatic(FileUtils::class.java).use { fileUtils ->
            Mockito.mockStatic(AnalyticsTracker::class.java).use {
                fileUtils.`when`<String?> { FileUtils.getFileExtension(context, uri) }.thenReturn("JSON")
                fileUtils.`when`<InputStream> { FileUtils.openInputStream(context, uri) }
                    .thenAnswer { json.byteInputStream() }

                val count = Importer.fromUri(context, uri, notesRepository, tagsRepository)

                assertEquals(2, count)
                fileUtils.verify({ FileUtils.readFile(context, uri) }, never())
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

    @Test
    fun aJsonFileIsOpenedOnceSoAFailingReopenCannotLeaveAPartialImport() {
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenAnswer { noteWithTags() }
        var opens = 0

        val count = importFile("notes.json", "application/json") {
            if (++opens == 1) TWO_NOTES.byteInputStream() else failingHalfWay(TWO_NOTES)
        }

        assertEquals(2, count)
        assertEquals(1, opens)
        assertNoCopyIsLeft()
    }

    @Test
    fun aReadThatFailsHalfWaySavesNothing() {
        val exception = assertThrows(Importer.ImportException::class.java) {
            importFile("notes.json", "application/json") { failingHalfWay(TWO_NOTES) }
        }

        assertEquals(Importer.FailureReason.FileError, exception.reason)
        verifyNoInteractions(notesRepository, tagsRepository)
        assertNoCopyIsLeft()
    }

    // An export written over a longer one by a provider that does not truncate.
    @Test
    fun whatFollowsTheExportIsIgnored() {
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenAnswer { noteWithTags() }

        listOf("\n  \"content\": \"old\"\n    }\n  ]\n}", "}", " {}", "\u0000\u0000", "\"").forEach { tail ->
            assertEquals(tail, 2, importFile("notes.json", "application/json", TWO_NOTES + tail))
        }
    }

    @Test
    fun jsonThatIsNotStrictStillImports() {
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenAnswer { noteWithTags() }

        listOf(
            """// mine
                {activeNotes: [{'content': 'a'}; /* b */ {content = b}]}""",
            """{"activeNotes":[{"creationDate":"bad","creationDate":"2024-01-15T10:20:30.000Z"},{}]}""",
        ).forEach { json ->
            assertEquals(json, 2, importFile("notes.json", "application/json", json))
        }
    }

    @Test
    fun aValueThatCannotBeReadIntoANoteAbortsBeforeAnySave() {
        val json = """{"activeNotes":[{"content":"a"},{"content":"b","x":1e999}]}"""

        val exception = assertThrows(Importer.ImportException::class.java) {
            importFile("notes.json", "application/json", json)
        }

        assertEquals(Importer.FailureReason.ParseError, exception.reason)
        verifyNoInteractions(notesRepository, tagsRepository)
        assertNoCopyIsLeft()

        val text = noteWithTags()
        whenever(notesRepository.noteForImport(json + "\n")).thenReturn(text)
        assertEquals(1, importFile("notes.json", "text/plain", json))
        verify(notesRepository).saveImportedNote(text)
        verify(notesRepository, never()).noteForImport(any<JSONObject>())
        assertNoCopyIsLeft()
    }

    @Test
    fun aBrokenUnicodeEscapeIsAParseError() {
        val json = """{"activeNotes":[{"content":"\uZZZZ"}]}"""

        val exception = assertThrows(Importer.ImportException::class.java) {
            importFile("notes.json", "application/json", json)
        }
        assertEquals(Importer.FailureReason.ParseError, exception.reason)

        val text = noteWithTags()
        whenever(notesRepository.noteForImport(json + "\n")).thenReturn(text)
        assertEquals(1, importFile("notes.json", "text/plain", json))
    }

    @Test
    fun theStartUpCleanUpDeletesACopyLeftByAKilledImport() {
        folder.newFile("notes-import-123.tmp").writeText("note text")
        folder.newFile("other")

        NotesExport.deleteLeftovers(folder.root)

        assertEquals(listOf("other"), folder.root.list()!!.toList())
    }

    private fun assertNoCopyIsLeft() = assertEquals(emptyList<String>(), folder.root.list()!!.toList())

    private fun failingHalfWay(content: String): InputStream = SequenceInputStream(
        content.substring(0, content.length / 2).byteInputStream(),
        object : InputStream() {
            override fun read(): Int = throw IOException("connection lost")
        },
    )

    private fun importFile(displayName: String, mimeType: String, content: String): Int =
        importFile(displayName, mimeType) { content.byteInputStream() }

    private fun importFile(displayName: String, mimeType: String, open: () -> InputStream): Int {
        val cursor = mock<Cursor> {
            on { moveToFirst() } doReturn true
            on { getColumnIndex(OpenableColumns.DISPLAY_NAME) } doReturn 0
            on { getString(0) } doReturn displayName
        }
        val uri = mock<Uri>()
        val resolver = mock<ContentResolver> {
            on { query(eq(uri), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()) } doReturn cursor
            on { getType(uri) } doReturn mimeType
            on { openInputStream(uri) } doAnswer { open() }
        }
        val context = mock<Context> {
            on { contentResolver } doReturn resolver
            on { cacheDir } doReturn folder.root
        }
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

    private companion object {
        const val TWO_NOTES = """{"activeNotes":[{"content":"a"},{"content":"b"}]}"""
    }
}
