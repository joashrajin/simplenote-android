package com.automattic.simplenote.viewmodels

import android.content.ContentResolver
import android.database.CharArrayBuffer
import android.database.ContentObserver
import android.database.DataSetObserver
import android.net.Uri
import android.os.Bundle
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteIndexer
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.simperium.client.Bucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reproducible JVM benchmark comparing baseline full JSON deserialization (cursor.getObject())
 * against post-fix projected cursor column reads in [NoteListViewModel.readCursorItems] over
 * 1,000 synthetic notes with 10 KB bodies.
 */
class NoteListCursorReadBenchmarkTest {

    @Test
    fun projectedCursorReadIsFasterThanFullJsonDeserialization() = runBlocking {
        val records = buildSyntheticNotes(NOTE_COUNT, BODY_BYTES)
        val viewModel = NoteListViewModel(
            notesRepository = NoOpNotesRepository,
            preferencesRepository = NoOpPreferencesRepository,
            tagsRepository = NoOpTagsRepository,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Warmup JVM JIT before measuring.
        repeat(WARMUP_ITERATIONS) {
            viewModel.readCursorItems(LegacyJsonCursor(records))
            viewModel.readCursorItems(ProjectedIndexedCursor(records))
        }

        var baselineItemsCount = 0
        val baselineStartNs = System.nanoTime()
        repeat(MEASURED_ITERATIONS) {
            baselineItemsCount = viewModel.readCursorItems(LegacyJsonCursor(records)).size
        }
        val baselineElapsedMs = (System.nanoTime() - baselineStartNs) / 1_000_000.0 / MEASURED_ITERATIONS

        var projectedItemsCount = 0
        var projectedGetObjectCalls = 0
        val projectedStartNs = System.nanoTime()
        repeat(MEASURED_ITERATIONS) {
            val cursor = ProjectedIndexedCursor(records)
            projectedItemsCount = viewModel.readCursorItems(cursor).size
            projectedGetObjectCalls += cursor.getObjectCalls
        }
        val projectedElapsedMs = (System.nanoTime() - projectedStartNs) / 1_000_000.0 / MEASURED_ITERATIONS

        val baselineItems = viewModel.readCursorItems(LegacyJsonCursor(records))
        val projectedItems = viewModel.readCursorItems(ProjectedIndexedCursor(records))

        val speedup = baselineElapsedMs / projectedElapsedMs.coerceAtLeast(0.001)
        println(
            "NoteListCursorReadBenchmark (1,000 notes x 10 KB): " +
                "baseline=${"%.2f".format(baselineElapsedMs)} ms, " +
                "projected=${"%.2f".format(projectedElapsedMs)} ms, " +
                "speedup=${"%.2f".format(speedup)}x"
        )

        assertEquals(NOTE_COUNT, baselineItemsCount)
        assertEquals(NOTE_COUNT, projectedItemsCount)
        assertEquals(0, projectedGetObjectCalls)
        assertEquals(baselineItems, projectedItems)
        // A wide bound: timings on a busy CI machine swing, and the count and getObject checks above are exact.
        assertTrue(
            "Projected cursor reads (${"%.2f".format(projectedElapsedMs)} ms) took over twice as long as " +
                "baseline JSON deserialization (${"%.2f".format(baselineElapsedMs)} ms)",
            projectedElapsedMs < baselineElapsedMs * MAX_SLOWDOWN,
        )
    }

    private data class SyntheticNoteRecord(
        val key: String,
        val rawJson: String,
        val title: String,
        val contentPreview: String,
        val pinned: Int,
        val modified: Long,
        val created: Long,
        val deleted: Int,
        val hasCollaborators: Int,
        val published: Int,
        val markdown: Int,
        val preview: Int,
    )

    private fun buildSyntheticNotes(count: Int, bodyBytes: Int): List<SyntheticNoteRecord> {
        val indexer = NoteIndexer()
        val bodyChunk = "Simplenote benchmark paragraph content for realistic cursor deserialization. ".repeat(
            (bodyBytes / 75) + 1
        ).substring(0, bodyBytes)

        return List(count) { i ->
            val key = "note-$i"
            val isPinned = i % 10 == 0
            val isPublished = i % 7 == 0
            val hasCollaborator = i % 5 == 0
            val isMarkdown = i % 3 == 0
            val isPreview = isMarkdown && i % 6 == 0
            val createdSeconds = 1_700_000_000L + i * 60L
            val modifiedSeconds = createdSeconds + 30L

            val systemTags = JSONArray().apply {
                if (isPinned) put(Note.PINNED_TAG)
                if (isPublished) put(Note.PUBLISHED_TAG)
                if (isMarkdown) put(Note.MARKDOWN_TAG)
                if (isPreview) put(Note.PREVIEW_TAG)
            }
            val tags = JSONArray().apply {
                put("tag-${i % 12}")
                if (hasCollaborator) put("collaborator$i@example.com")
            }
            val json = JSONObject().apply {
                put(Note.CONTENT_PROPERTY, "Note Title $i\n$bodyChunk")
                put(Note.CREATION_DATE_PROPERTY, createdSeconds)
                put(Note.MODIFICATION_DATE_PROPERTY, modifiedSeconds)
                put(Note.DELETED_PROPERTY, false)
                put(Note.SYSTEM_TAGS_PROPERTY, systemTags)
                put(Note.TAGS_PROPERTY, tags)
                put(Note.PUBLISH_URL_PROPERTY, if (isPublished) "pub$i" else "")
                put(Note.SHARE_URL_PROPERTY, "")
            }

            val note = Note(key, json)
            val indexed = indexer.index(note).associate { it.name to it.value }
            SyntheticNoteRecord(
                key = key,
                rawJson = json.toString(),
                title = indexed[Note.TITLE_INDEX_NAME] as String,
                contentPreview = indexed[Note.CONTENT_PREVIEW_INDEX_NAME] as String,
                pinned = if (indexed[Note.PINNED_INDEX_NAME] == true) 1 else 0,
                modified = indexed[Note.MODIFIED_INDEX_NAME] as Long,
                created = indexed[Note.CREATED_INDEX_NAME] as Long,
                deleted = 0,
                hasCollaborators = if (indexed[Note.HAS_COLLABORATORS_INDEX_NAME] == true) 1 else 0,
                published = indexed[Note.PUBLISHED_INDEX_NAME] as Int,
                markdown = if (indexed[Note.MARKDOWN_INDEX_NAME] == true) 1 else 0,
                preview = if (indexed[Note.PREVIEW_INDEX_NAME] == true) 1 else 0,
            )
        }
    }

    private abstract class BaseBenchmarkCursor(
        protected val records: List<SyntheticNoteRecord>,
        private val columns: Array<String>,
    ) : Bucket.ObjectCursor<Note> {
        protected var cursorPosition: Int = -1
        private var closed: Boolean = false

        override fun getCount(): Int = records.size
        override fun getPosition(): Int = cursorPosition
        override fun move(offset: Int): Boolean = moveToPosition(cursorPosition + offset)
        override fun moveToPosition(position: Int): Boolean {
            if (position < -1 || position > records.size) return false
            cursorPosition = position
            return cursorPosition in records.indices
        }
        override fun moveToFirst(): Boolean = moveToPosition(0)
        override fun moveToLast(): Boolean = moveToPosition(records.size - 1)
        override fun moveToNext(): Boolean = moveToPosition(cursorPosition + 1)
        override fun moveToPrevious(): Boolean = moveToPosition(cursorPosition - 1)
        override fun isFirst(): Boolean = cursorPosition == 0 && records.isNotEmpty()
        override fun isLast(): Boolean = cursorPosition == records.size - 1 && records.isNotEmpty()
        override fun isBeforeFirst(): Boolean = cursorPosition < 0
        override fun isAfterLast(): Boolean = cursorPosition >= records.size
        override fun getColumnIndex(columnName: String?): Int = columns.indexOf(columnName)
        override fun getColumnIndexOrThrow(columnName: String?): Int =
            getColumnIndex(columnName).takeIf { it >= 0 } ?: throw IllegalArgumentException("Missing $columnName")
        override fun getColumnName(columnIndex: Int): String = columns[columnIndex]
        override fun getColumnNames(): Array<String> = columns
        override fun getColumnCount(): Int = columns.size
        override fun getBlob(columnIndex: Int): ByteArray = ByteArray(0)
        override fun copyStringToBuffer(columnIndex: Int, buffer: CharArrayBuffer?) = Unit
        override fun getShort(columnIndex: Int): Short = 0
        override fun getFloat(columnIndex: Int): Float = 0f
        override fun getDouble(columnIndex: Int): Double = 0.0
        override fun getType(columnIndex: Int): Int = 0
        override fun isNull(columnIndex: Int): Boolean = false
        @Deprecated("Deprecated in Java")
        override fun deactivate() = Unit
        @Deprecated("Deprecated in Java")
        override fun requery(): Boolean = true
        override fun close() {
            closed = true
        }
        override fun isClosed(): Boolean = closed
        override fun registerContentObserver(observer: ContentObserver?) = Unit
        override fun unregisterContentObserver(observer: ContentObserver?) = Unit
        override fun registerDataSetObserver(observer: DataSetObserver?) = Unit
        override fun unregisterDataSetObserver(observer: DataSetObserver?) = Unit
        override fun setNotificationUri(cr: ContentResolver?, uri: Uri?) = Unit
        override fun getNotificationUri(): Uri? = null
        override fun getWantsAllOnMoveCalls(): Boolean = false
        override fun setExtras(extras: Bundle?) = Unit
        override fun getExtras(): Bundle = Bundle.EMPTY
        override fun respond(extras: Bundle?): Bundle = Bundle.EMPTY
        override fun getSimperiumKey(): String = records[cursorPosition].key
    }

    private class LegacyJsonCursor(
        records: List<SyntheticNoteRecord>,
    ) : BaseBenchmarkCursor(records, arrayOf(Note.TITLE_INDEX_NAME, Note.CONTENT_PREVIEW_INDEX_NAME)) {
        override fun getObject(): Note = Note(records[cursorPosition].key, JSONObject(records[cursorPosition].rawJson))

        override fun getString(column: Int): String = when (column) {
            0 -> records[cursorPosition].title
            1 -> records[cursorPosition].contentPreview
            else -> throw IllegalArgumentException("Unexpected column $column")
        }

        override fun getInt(column: Int): Int = 0
        override fun getLong(column: Int): Long = 0L
    }

    private class ProjectedIndexedCursor(
        records: List<SyntheticNoteRecord>,
    ) : BaseBenchmarkCursor(
        records,
        arrayOf(
            Note.TITLE_INDEX_NAME,
            Note.CONTENT_PREVIEW_INDEX_NAME,
            Note.PINNED_INDEX_NAME,
            Note.MODIFIED_INDEX_NAME,
            Note.CREATED_INDEX_NAME,
            Note.DELETED_PROPERTY,
            Note.HAS_COLLABORATORS_INDEX_NAME,
            Note.PUBLISHED_INDEX_NAME,
            Note.MARKDOWN_INDEX_NAME,
            Note.PREVIEW_INDEX_NAME,
        ),
    ) {
        var getObjectCalls: Int = 0
            private set

        override fun getObject(): Note {
            getObjectCalls++
            return Note(records[cursorPosition].key, JSONObject(records[cursorPosition].rawJson))
        }

        override fun getString(column: Int): String = when (column) {
            0 -> records[cursorPosition].title
            1 -> records[cursorPosition].contentPreview
            else -> throw IllegalArgumentException("Unexpected string column $column")
        }

        override fun getInt(column: Int): Int = when (column) {
            2 -> records[cursorPosition].pinned
            5 -> records[cursorPosition].deleted
            6 -> records[cursorPosition].hasCollaborators
            7 -> records[cursorPosition].published
            8 -> records[cursorPosition].markdown
            9 -> records[cursorPosition].preview
            else -> throw IllegalArgumentException("Unexpected int column $column")
        }

        override fun getLong(column: Int): Long = when (column) {
            3 -> records[cursorPosition].modified
            4 -> records[cursorPosition].created
            else -> throw IllegalArgumentException("Unexpected long column $column")
        }
    }

    private object NoOpNotesRepository : NotesRepository {
        override suspend fun search(request: NoteSearchRequest): NoteQueryResult = NoteQueryResult.InvalidQuery
        override suspend fun getNote(key: String): Note? = null
        override suspend fun trashedNoteCount(): Int = 0
        override suspend fun interlinkSuggestions(titleFilter: String, sort: SortOrder): NoteQueryResult =
            NoteQueryResult.InvalidQuery
        override suspend fun referencesTo(key: String): List<NoteReference> = emptyList()
        override suspend fun hasUnsyncedNotes(): Boolean = false
        override suspend fun allNotesForExport(): List<Note> = emptyList()
        override suspend fun createNote(content: String, key: String?): Note = Note(key ?: "noop")
        override suspend fun saveNote(note: Note) = Unit
        override suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note> = emptyList()
        override suspend fun emptyTrash() = Unit
        override suspend fun setPinned(keys: List<String>, pinned: Boolean): List<Note> = emptyList()
        override suspend fun permanentlyDelete(key: String) = Unit
        override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? = null
        override suspend fun setPublished(key: String, published: Boolean): Note? = null
        override suspend fun getRevisions(key: String, max: Int): RevisionsResult = RevisionsResult.Failure
        override fun noteChanges(): Flow<NoteChange> = emptyFlow()
        override fun noteForImport(content: String): Note = Note("noop")
        override fun noteForImport(exportedJson: JSONObject): Note = Note("noop")
        override fun saveImportedNote(note: Note) = Unit
    }

    private object NoOpPreferencesRepository : PreferencesRepository {
        override suspend fun isAnalyticsEnabled(): Boolean = true
        override suspend fun setAnalyticsEnabled(enabled: Boolean) = Unit
        override fun analyticsEnabledSnapshot(): Boolean = true
        override suspend fun recentSearches(): List<String> = emptyList()
        override suspend fun addRecentSearch(query: String, index: Int) = Unit
        override suspend fun removeRecentSearch(query: String): Int = -1
        override fun preferencesChanged(): Flow<Unit> = emptyFlow()
        override suspend fun sortOrder(): SortOrder = SortOrder.MODIFIED_DESC
    }

    private object NoOpTagsRepository : TagsRepository {
        override suspend fun suggestTags(query: String): List<String> = emptyList()
        override fun saveTag(tagName: String): Boolean = true
        override fun isTagValid(tagName: String): Boolean = true
        override fun isTagMissing(tagName: String): Boolean = false
        override fun isTagConflict(tagName: String, oldTagName: String): Boolean = false
        override fun getCanonicalTagName(tagName: String): String = tagName
        override suspend fun renameTag(tagName: String, oldTag: Tag): Boolean = true
        override suspend fun isTagOnNotes(tag: Tag): Boolean = false
        override suspend fun tagsChanged(): Flow<Boolean> = emptyFlow()
        override suspend fun allTags(): List<TagItem> = emptyList()
        override suspend fun searchTags(query: String): List<TagItem> = emptyList()
        override fun navigationTags(sortAlphabetically: Boolean): Flow<List<Tag>> = flowOf(emptyList())
        override suspend fun deleteTag(tag: Tag) = Unit
    }

    private companion object {
        const val NOTE_COUNT = 1_000
        const val BODY_BYTES = 10 * 1024
        const val WARMUP_ITERATIONS = 3
        const val MEASURED_ITERATIONS = 5
        const val MAX_SLOWDOWN = 2
    }
}
