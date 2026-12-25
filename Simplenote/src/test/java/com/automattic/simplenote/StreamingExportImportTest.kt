package com.automattic.simplenote

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.repositories.NotesExportSource
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.FileUtils
import com.simperium.client.Bucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class StreamingExportImportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun streamingExportMatchesLegacyJsonSchemaIndentAndUnescapedSlashes() = runBlocking {
        val active = mockNote(
            key = "active-1",
            content = "Hello https://simplenote.com/path — UTF-8: café 🚀",
            creationDate = "2023-05-01T10:20:30.000Z",
            modificationDate = "2023-05-02T11:21:31.500Z",
            pinned = true,
            markdown = true,
            tags = listOf("zeta", "Alpha", "beta"),
            publishedUrl = "https://simp.ly/p/abc123",
            deleted = false,
        )
        val trashed = mockNote(
            key = "trashed-1",
            content = "Deleted note",
            creationDate = "2023-01-01T00:00:00.000Z",
            modificationDate = "2023-01-02T00:00:00.000Z",
            deleted = true,
        )
        val notes = listOf(active, trashed)

        val repo = mock<NotesRepository> {
            on { openNotesForExport() } doReturn NotesExportSource { isUnsynced, trashedFilter, action ->
                for (note in notes) {
                    if (isUnsynced && !note.isNew && !note.isModified) continue
                    if (trashedFilter != null && note.isDeleted != trashedFilter) continue
                    action(note)
                }
            }
        }

        val file = tempFolder.newFile("export.json")
        val success = NotesExport.write(context.contentResolver, Uri.fromFile(file), false, repo)
        assertTrue(success)

        val streamedJson = file.readText(Charsets.UTF_8)
        val expectedLegacyJson = legacyExportJson(notes, isUnsyncedNotes = false)

        assertEquals(expectedLegacyJson, streamedJson)
        assertTrue(streamedJson.contains("https://simp.ly/p/abc123"))
        assertFalse(streamedJson.contains("\\/"))
    }

    @Test
    fun streamingExportWithUnsyncedFilterSkipsSyncedNotesWithoutMaterializingList() = runBlocking {
        val synced = mockNote(key = "synced", content = "Synced", isNew = false, isModified = false)
        val newActive = mockNote(key = "new-1", content = "New", isNew = true, isModified = false)
        val modTrashed = mockNote(
            key = "mod-t",
            content = "Modified trashed",
            isNew = false,
            isModified = true,
            deleted = true,
        )

        val cursor1 = cursorOf(synced, newActive, modTrashed)
        val cursor2 = cursorOf(synced, newActive, modTrashed)
        val bucket = mock<Bucket<Note>>()
        whenever(bucket.allObjects()).thenReturn(cursor1, cursor2)

        val repository = SimperiumNotesRepository(bucket, SearchQueryBuilder(), Dispatchers.Unconfined)
        val file = tempFolder.newFile("unsynced.json")

        val success = NotesExport.write(context.contentResolver, Uri.fromFile(file), true, repository)

        assertTrue(success)
        verify(cursor1).close()
        verify(cursor2).close()

        val root = JSONObject(file.readText(Charsets.UTF_8))
        val activeIds = (0 until root.getJSONArray("activeNotes").length()).map {
            root.getJSONArray("activeNotes").getJSONObject(it).getString("id")
        }
        val trashedIds = (0 until root.getJSONArray("trashedNotes").length()).map {
            root.getJSONArray("trashedNotes").getJSONObject(it).getString("id")
        }
        assertEquals(listOf("new-1"), activeIds)
        assertEquals(listOf("mod-t"), trashedIds)
    }

    @Test
    fun streamingExportPreservesUnstoredPrecedenceAndExcludesPermanentlyDeletedKeys() = runBlocking {
        val fixture = NotesBucketFixture()
        val repository = SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), Dispatchers.Unconfined)
        fixture.addSyncedNote("other", "other")
        fixture.addSyncedNote("note", "synced")
        fixture.addSyncedNote("deleted", "deleted") { isDeleted = true }
        val edited: Note = fixture.bucket.get("note")
        edited.content = "typed"
        edited.save()
        repository.createNote("new", "new")
        repository.permanentlyDelete("deleted")

        val visited = mutableListOf<Note>()
        repository.openNotesForExport().forEachNote(isUnsyncedNotes = false, trashed = null) { visited.add(it) }

        assertEquals(listOf("other", "typed", "new"), visited.map { it.content })
        assertEquals(listOf(false, true, true), visited.map { it.isModified })
    }

    @Test
    fun streamingExportReturnsFalseWhenFileCannotBeOpened() = runBlocking {
        val resolver = mock<ContentResolver> {
            on { openFileDescriptor(any(), any()) } doReturn null
        }
        val repo = mock<NotesRepository> {
            on { openNotesForExport() } doReturn NotesExportSource { _, _, _ -> }
        }

        assertFalse(NotesExport.write(resolver, mock(), false, repo))
    }

    @Test
    fun streamingJsonImportFromUriDoesNotCallFileUtilsReadFileAndPreservesTagsAndTrash() {
        val json = """
            {
              "activeNotes": [
                {
                  "id": "a1",
                  "content": "Active note",
                  "creationDate": "2023-05-01T10:20:30.000Z",
                  "lastModified": "2023-05-02T11:21:31.500Z",
                  "pinned": true,
                  "markdown": true,
                  "tags": ["good", "bad"]
                }
              ],
              "trashedNotes": [
                {
                  "id": "t1",
                  "content": "Trashed note",
                  "creationDate": "2023-01-01T00:00:00.000Z",
                  "lastModified": "2023-01-02T00:00:00.000Z"
                }
              ]
            }
        """.trimIndent()
        val file = tempFolder.newFile("backup.json").apply { writeText(json, Charsets.UTF_8) }
        val uri = Uri.fromFile(file)

        val activeNote = mock<Note> { on { tags } doReturn listOf("good", "bad") }
        val trashedNote = mock<Note> { on { tags } doReturn emptyList() }
        val notesRepo = mock<NotesRepository>()
        val tagsRepo = mock<TagsRepository>()
        whenever(notesRepo.noteForImport(any<JSONObject>())).thenReturn(activeNote, trashedNote)
        whenever(tagsRepo.saveTag("good")).thenReturn(true)
        whenever(tagsRepo.saveTag("bad")).thenReturn(false)

        Mockito.mockStatic(FileUtils::class.java, Mockito.CALLS_REAL_METHODS).use { fileUtils ->
            fileUtils.`when`<String?> { FileUtils.getFileExtension(any(), any()) }.thenReturn("json")

            Importer.fromUri(context, uri, notesRepo, tagsRepo)

            fileUtils.verify({ FileUtils.readFile(any(), any()) }, never())
        }

        verify(tagsRepo).saveTag("good")
        verify(tagsRepo).saveTag("bad")
        verify(activeNote).removeTag("bad")
        verify(activeNote, never()).removeTag("good")
        verify(activeNote, never()).isDeleted = true
        verify(trashedNote).isDeleted = true
        verify(notesRepo).saveImportedNote(activeNote)
        verify(notesRepo).saveImportedNote(trashedNote)
    }

    @Test
    fun streamingJsonImportAbortsBeforeAnySaveWhenErrorOccursInLaterNoteOrTrashedNotes() {
        val badPayloads = listOf(
            // Bad timestamp in 2nd active note
            """{"activeNotes":[{"content":"ok","creationDate":"2023-05-01T10:20:30.000Z"},{"content":"bad","creationDate":"not-a-date"}]}""",
            // Bad timestamp in trashedNotes after valid activeNotes
            """{"activeNotes":[{"content":"ok","creationDate":"2023-05-01T10:20:30.000Z"}],"trashedNotes":[{"content":"bad","lastModified":"invalid"}]}""",
            // Non-array trashedNotes after valid activeNotes
            """{"activeNotes":[{"content":"ok"}],"trashedNotes":123}""",
            // Truncated JSON in trashedNotes after valid activeNotes
            """{"activeNotes":[{"content":"ok"}],"trashedNotes":[{"content":"cut""",
            // Missing both sections
            """{"other":[]}""",
            // Trailing tokens after valid root object
            """{"activeNotes":[{"content":"ok"}]} trailing""",
        )

        for ((index, payload) in badPayloads.withIndex()) {
            val file = tempFolder.newFile("bad-$index.json").apply { writeText(payload, Charsets.UTF_8) }
            val notesRepo = mock<NotesRepository>()
            val tagsRepo = mock<TagsRepository>()

            Mockito.mockStatic(FileUtils::class.java, Mockito.CALLS_REAL_METHODS).use { fileUtils ->
                fileUtils.`when`<String?> { FileUtils.getFileExtension(any(), any()) }.thenReturn("json")

                val exception = assertThrows(Importer.ImportException::class.java) {
                    Importer.fromUri(context, Uri.fromFile(file), notesRepo, tagsRepo)
                }

                assertEquals("Payload #$index should fail with ParseError", Importer.FailureReason.ParseError, exception.reason)
                verifyNoInteractions(notesRepo)
                verifyNoInteractions(tagsRepo)
            }
        }
    }

    @Test
    fun streamingJsonImportMapsIoExceptionToFileError() {
        val missingFile = File(tempFolder.root, "does-not-exist.json")
        val notesRepo = mock<NotesRepository>()
        val tagsRepo = mock<TagsRepository>()

        Mockito.mockStatic(FileUtils::class.java, Mockito.CALLS_REAL_METHODS).use { fileUtils ->
            fileUtils.`when`<String?> { FileUtils.getFileExtension(any(), any()) }.thenReturn("json")

            val exception = assertThrows(Importer.ImportException::class.java) {
                Importer.fromUri(context, Uri.fromFile(missingFile), notesRepo, tagsRepo)
            }

            assertEquals(Importer.FailureReason.FileError, exception.reason)
            verifyNoInteractions(notesRepo)
            verifyNoInteractions(tagsRepo)
        }
    }

    @Test
    fun utcIsoDateFormatIsReusedPerThreadAndThreadSafe() {
        val first = DateTimeUtils.getUtcIsoDateFormat()
        val second = DateTimeUtils.getUtcIsoDateFormat()
        assertSame(first, second)

        assertEquals("2013-09-12T20:47:03.000Z", Note.numberToDateString(1379018823L))
        assertEquals("2013-09-12T20:47:03.500Z", Note.numberToDateString(1379018823.5))
        assertEquals(1379018823500L, DateTimeUtils.getDateCalendar("2013-09-12T20:47:03.500Z").timeInMillis)

        val timestamps = listOf(1379018823L, 1700000000L)
        val expected = timestamps.map { Note.numberToDateString(it) }
        val start = CyclicBarrier(2)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val threadFormats = executor.invokeAll(
                timestamps.indices.map { index ->
                    Callable {
                        start.await()
                        val threadFormat = DateTimeUtils.getUtcIsoDateFormat()
                        repeat(2_000) {
                            val formatted = Note.numberToDateString(timestamps[index])
                            assertEquals(expected[index], formatted)
                            assertEquals(timestamps[index] * 1000L, DateTimeUtils.parseUtcIsoDateMillis(formatted))
                        }
                        threadFormat
                    }
                }
            ).map { it.get() }

            assertNotSame(threadFormats[0], threadFormats[1])
        } finally {
            executor.shutdown()
        }
    }

    private fun legacyExportJson(notes: List<Note>, isUnsyncedNotes: Boolean): String {
        val activeNotes = JSONArray()
        val trashedNotes = JSONArray()
        for (note in notes) {
            if (isUnsyncedNotes && !note.isNew && !note.isModified) continue
            val noteJson = JSONObject()
            noteJson.put("id", note.simperiumKey)
            noteJson.put("content", note.content)
            noteJson.put("creationDate", note.creationDateString)
            noteJson.put("lastModified", note.modificationDateString)
            if (note.isPinned) noteJson.put("pinned", true)
            if (note.isMarkdownEnabled) noteJson.put("markdown", true)
            val tags = note.tags
            if (tags.isNotEmpty()) {
                noteJson.put("tags", JSONArray(tags.sortedWith(String.CASE_INSENSITIVE_ORDER)))
            }
            if (note.publishedUrl.isNotEmpty()) noteJson.put("publicURL", note.publishedUrl)
            if (note.isDeleted) trashedNotes.put(noteJson) else activeNotes.put(noteJson)
        }
        val account = JSONObject()
        account.put("activeNotes", activeNotes)
        account.put("trashedNotes", trashedNotes)
        return account.toString(2).replace("\\/", "/")
    }

    private fun cursorOf(vararg notes: Note): Bucket.ObjectCursor<Note> {
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        var index = -1
        whenever(cursor.moveToNext()).thenAnswer {
            index++
            index < notes.size
        }
        whenever(cursor.getObject()).thenAnswer { notes[index] }
        return cursor
    }

    private fun mockNote(
        key: String,
        content: String,
        creationDate: String = "2023-05-01T10:20:30.000Z",
        modificationDate: String = "2023-05-02T11:21:31.000Z",
        pinned: Boolean = false,
        markdown: Boolean = false,
        tags: List<String> = emptyList(),
        publishedUrl: String = "",
        deleted: Boolean = false,
        isNew: Boolean = false,
        isModified: Boolean = false,
    ): Note = mock {
        on { simperiumKey } doReturn key
        on { this.content } doReturn content
        on { creationDateString } doReturn creationDate
        on { modificationDateString } doReturn modificationDate
        on { isPinned } doReturn pinned
        on { isMarkdownEnabled } doReturn markdown
        on { this.tags } doReturn tags
        on { this.publishedUrl } doReturn publishedUrl
        on { isDeleted } doReturn deleted
        on { this.isNew } doReturn isNew
        on { this.isModified } doReturn isModified
    }
}
