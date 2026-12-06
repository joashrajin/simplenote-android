package com.automattic.simplenote

import android.app.Application
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.simperium.client.Bucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteMarkdownFragmentTest {

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val repository = FakeNotesRepository()

    @Test
    fun markdownContentDoesNotInjectRemoteStylesheets() {
        val css = "<style>body { color: #123456; }</style>"
        val html = NoteMarkdownFragment.getMarkdownFormattedContent(css, "# Local heading")
        val remoteStylesheet = Regex("""<link\b[^>]*href=["']https?://""", RegexOption.IGNORE_CASE)

        assertFalse(
            "Generated preview HTML must not reference Google Fonts",
            html.contains("fonts.googleapis.com", ignoreCase = true)
        )
        assertFalse(
            "Generated preview HTML must not inject remote stylesheet links",
            remoteStylesheet.containsMatchIn(html)
        )
        assertTrue(html.contains("<meta name=\"viewport\""))
        assertTrue(html.contains(css))
        assertTrue(html.contains("<h1>Local heading</h1>"))
    }

    @Test
    fun `crlf and lf notes render identically`() {
        val lf = "```\ncode\n```\n\ntext after"
        val crlf = lf.replace("\n", "\r\n")
        assertEquals(
            NoteMarkdownFragment.getMarkdownFormattedContent("", lf),
            NoteMarkdownFragment.getMarkdownFormattedContent("", crlf)
        )
    }

    @Test
    fun initialLoadRendersMarkdown() = runTest {
        val note = Note("note1").apply { content = "# Title\n\nBody text" }
        repository.notes["note1"] = note

        val streams = NoteEditorStreams(repository, backgroundScope)
        var loadedNote: Note? = null

        streams.loadNote("note1") { noteResult ->
            loadedNote = noteResult
        }
        runCurrent()

        assertEquals("note1", loadedNote?.simperiumKey)
        assertEquals("# Title\n\nBody text", loadedNote?.content)
        val html = NoteMarkdownFragment.getMarkdownFormattedContent("", loadedNote!!.content)
        assertTrue(html.contains("<h1>Title</h1>"))
    }

    @Test
    fun remoteChangeToOpenNoteRendersUpdatedMarkdown() = runTest {
        val initialNote = Note("note1").apply { content = "Old Content" }
        val updatedNote = Note("note1").apply { content = "Updated Content" }
        repository.notes["note1"] = initialNote

        val streams = NoteEditorStreams(repository, backgroundScope)
        var currentOpenNote: Note? = initialNote
        val renderedContent = mutableListOf<String>()

        val listener = object : NoteEditorStreams.ChangeListener {
            override fun currentNoteKey(): String? = currentOpenNote?.simperiumKey

            override fun onNoteModifiedRemotely(refreshed: Note) {
                currentOpenNote = refreshed
                renderedContent.add(refreshed.content)
            }

            override fun onNoteSaved(note: Note) {}
        }

        streams.startChangeCollection(listener)
        runCurrent()

        repository.notes["note1"] = updatedNote
        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "note1"))
        runCurrent()

        assertEquals(listOf("Updated Content"), renderedContent)
        assertEquals("Updated Content", currentOpenNote?.content)
    }

    @Test
    fun changeToDifferentNoteDoesNotReRenderOpenNote() = runTest {
        val openNote = Note("note1").apply { content = "Open Note Content" }
        val otherNote = Note("note2").apply { content = "Other Note Content" }
        repository.notes["note1"] = openNote
        repository.notes["note2"] = otherNote

        val streams = NoteEditorStreams(repository, backgroundScope)
        var currentOpenNote: Note? = openNote
        val renderedContent = mutableListOf<String>()

        val listener = object : NoteEditorStreams.ChangeListener {
            override fun currentNoteKey(): String? = currentOpenNote?.simperiumKey

            override fun onNoteModifiedRemotely(refreshed: Note) {
                currentOpenNote = refreshed
                renderedContent.add(refreshed.content)
            }

            override fun onNoteSaved(note: Note) {}
        }

        streams.startChangeCollection(listener)
        runCurrent()

        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.MODIFY, "note2"))
        runCurrent()

        assertTrue(renderedContent.isEmpty())
    }

    private class FakeNotesRepository : NotesRepository {
        val changes = MutableSharedFlow<NoteChange>()
        val notes = mutableMapOf<String, Note>()

        override suspend fun getNote(key: String): Note? = notes[key]

        override suspend fun setPinned(keys: List<String>, pinned: Boolean) {}

        override suspend fun setPreviewEnabled(key: String, enabled: Boolean) {}

        override suspend fun setPublished(key: String, published: Boolean) {}

        override suspend fun setTrashed(keys: List<String>, trashed: Boolean) {}

        override suspend fun permanentlyDelete(key: String) {}

        override suspend fun getRevisions(key: String, max: Int): RevisionsResult = RevisionsResult.Failure

        override suspend fun referencesTo(key: String): List<NoteReference> = emptyList()

        override suspend fun interlinkSuggestions(titleFilter: String, sort: SortOrder): NoteQueryResult =
            NoteQueryResult.InvalidQuery

        override fun noteChanges(): Flow<NoteChange> = changes

        override suspend fun search(request: NoteSearchRequest): NoteQueryResult = error("unused")

        override suspend fun createNote(content: String, key: String?): Note = error("unused")

        override suspend fun saveNote(note: Note) = error("unused")

        override suspend fun emptyTrash() = error("unused")

        override suspend fun trashedNoteCount(): Int = error("unused")

        override suspend fun hasUnsyncedNotes(): Boolean = error("unused")

        override suspend fun allNotesForExport(): List<Note> = error("unused")

        override fun noteForImport(content: String): Note = error("unused")

        override fun noteForImport(exportedJson: JSONObject): Note = error("unused")

        override fun saveImportedNote(note: Note) = error("unused")
    }
}
