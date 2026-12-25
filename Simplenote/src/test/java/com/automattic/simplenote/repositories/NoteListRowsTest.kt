package com.automattic.simplenote.repositories

import android.database.AbstractWindowedCursor
import android.database.Cursor
import android.database.CursorIndexOutOfBoundsException
import android.database.CursorWrapper
import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.models.isCausedByChangedRows
import com.automattic.simplenote.models.nullIfTooLong
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.simperium.android.PersistentStore
import com.simperium.android.SearchStatements
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.storage.StorageProvider.BucketStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.util.Random

/**
 * The rows of a list, read without the notes' stored data, against the same query with that data and against a plain
 * reading of all the notes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteListRowsTest {
    private lateinit var bucket: Bucket<Note>
    private lateinit var database: SQLiteDatabase
    private lateinit var store: BucketStore<Note>
    private lateinit var repository: SimperiumNotesRepository
    private lateinit var withData: SimperiumNotesRepository
    private lateinit var viewModel: NoteListViewModel
    private val notes = LinkedHashMap<String, JSONObject>()

    @Before
    fun openStore() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        bucket = application.mBuckets.notes
        database = application.openOrCreateDatabase("simperium-store", 0, null)
        store = PersistentStore(database).createStore(Note.BUCKET_NAME, Note.Schema())
        // Still empty, so that this reads no notes to index them again.
        store.prepare(bucket)
        val statements = SearchStatements(database, Note.BUCKET_NAME, Note.Schema())
        repository = SimperiumNotesRepository(bucket, SearchQueryBuilder(), Dispatchers.IO) { statements }
        withData = SimperiumNotesRepository(bucket, SearchQueryBuilder(), Dispatchers.IO)
        val preferences = mock<PreferencesRepository> { on { preferencesChanged() } doReturn emptyFlow() }
        viewModel = NoteListViewModel(repository, preferences, mock(), Dispatchers.IO)
    }

    @After
    fun close() = database.close()

    @Test
    fun randomLibrariesReadAsAPlainReadingOfTheirNotes() = runBlocking {
        for (seed in 0 until LIBRARIES) {
            val random = Random(seed.toLong())
            storeLibrary(random, size = random.nextInt(60))
            repeat(REQUESTS_PER_LIBRARY) {
                val request = randomRequest(random)
                val message = "library $seed, $request"
                val rows = read(repository, request)

                assertEquals(message, read(withData, request), rows)
                assertEquals(message, plainReading(request).associateBy { it.simperiumKey }, rows.byKey())
                assertEquals(message, rows.size, rows.byKey().size)
                assertInOrder(message, request, rows.map { it.simperiumKey })
            }
        }
    }

    @Test
    fun aLongListIsReadInOneWindow() = runBlocking {
        val random = Random(1)
        database.beginTransaction()
        repeat(LONG_LIST) { index ->
            save("note$index", json(random).put("content", "Note $index\n" + "word ".repeat(300)), random)
        }
        database.setTransactionSuccessful()
        database.endTransaction()
        val request = NoteSearchRequest(NoteFilter.AllNotes, null, SortOrder.MODIFIED_DESC, pinnedFirst = true)

        val rows = window(repository, request)
        val rowsWithData = window(withData, request)

        assertEquals(rowsWithData.second, rows.second)
        assertEquals(rows.second, rows.first)
        assertEquals("the data of so many notes takes several windows", true, rowsWithData.first < rows.second)
    }

    // Reading such a note's data fails, which would end the whole list. One without dates has its row ask for it.
    @Test
    fun aNoteTooBigForAWindowOfRowsDoesNotStopTheList() = runBlocking {
        val big = JSONObject().put("content", "Big\n" + "x".repeat(3_000_000)).put("modificationDate", 1_600_000_002)
        save("big", big, ghost = true)
        save("small", JSONObject().put("content", "Small").put("modificationDate", 1_600_000_001), ghost = true)
        save("undated", JSONObject().put("content", "Undated\n" + "x".repeat(3_000_000)), ghost = true)

        val rows = read(repository, NoteSearchRequest(NoteFilter.AllNotes, null, SortOrder.MODIFIED_DESC, true))

        assertEquals(listOf("big", "small", "undated"), rows.map { it.simperiumKey })
        assertEquals("Undated", rows.last().title)
    }

    @Test
    fun aNoteTooBigForAWindowOfRowsReadsAsMissing() = runBlocking {
        val huge = JSONObject().put("content", "x".repeat(3_000_000))
        save("synced", huge, ghost = true)
        save("unsynced", huge, ghost = false)

        for (key in listOf("synced", "unsynced")) {
            assertNull(key, repository.getNote(key))
            assertNull(key, repository.getStoredNote(key))
            assertNull(key, repository.lookUpNote(key))
        }
        assertTrue(repository.isStored("synced"))
        assertTrue(repository.isStored("unsynced"))
        assertFalse(repository.isStored("never"))
        assertEquals(emptyList<Note>(), repository.setPinned(listOf("synced"), true))
        assertEquals(emptyList<Note>(), repository.setTrashed(listOf("synced"), true))
    }

    // Android 8.1 doesn't move to a row too long for its window, and Simperium reads before it all the same.
    @Test
    fun aNoteAndroid81CannotReadIsMissingToEveryoneWhoAsksForIt() = runBlocking {
        save("big", JSONObject().put("content", "Big"), ghost = true)
        save("after", JSONObject().put("content", "After"), ghost = true)
        unreadableAsOnAndroid81("big")

        assertThrows(BucketObjectMissingException::class.java) { bucket.get("big") }
        assertThrows(BucketObjectMissingException::class.java) { bucket.getNewest("big") }
        assertNull(repository.getNote("big"))
        assertTrue(repository.isStored("big"))
        assertEquals(emptyList<Note>(), repository.setPinned(listOf("big"), true))
        assertEquals(emptyList<Note>(), repository.setTrashed(listOf("big"), true))
        assertEquals("After", bucket.get("after").content)
    }

    @Test
    fun theIndexerGoesOnPastANoteAndroid81CannotRead() {
        save("big", JSONObject().put("content", "Big"), ghost = true)
        save("after", JSONObject().put("content", "After"), ghost = true)
        unreadableAsOnAndroid81("big")

        ReflectionHelpers.getField<BucketStore<Note>>(bucket, "mStorage").prepare(bucket)

        fun queued() = database.rawQuery("SELECT COUNT(*) FROM reindex_queue WHERE bucket = 'note'", null).use {
            it.moveToFirst()
            it.getInt(0)
        }
        val deadline = System.currentTimeMillis() + 10_000
        while (queued() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals("notes left to index", 0, queued())
    }

    // Under the app's guard, a store that fails for [key] as Android 8.1 does, and whose scan stops there.
    private fun unreadableAsOnAndroid81(key: String) {
        val real = ReflectionHelpers.getField<BucketStore<Note>>(bucket, "mStorage")
        val failing = object : BucketStore<Note> by real {
            override fun get(asked: String?): Note =
                if (asked == key) throw CursorIndexOutOfBoundsException(-1, 1) else real.get(asked)

            override fun all(): Bucket.ObjectCursor<Note> = mock()
        }
        ReflectionHelpers.setField(bucket, "mStorage", BackgroundWrites().guard(failing))
    }

    @Test
    fun aNoteThatCannotBeAskedAboutIsTakenToBeStored() = runBlocking {
        database.close()

        assertTrue(repository.isStored("any"))
    }

    // There a window that a row does not fit is left empty, and reading from it fails.
    @Test
    fun onAndroid81AndOlderARowTooLongShowsAsAnEmptyWindow() {
        fun failure(row: Int, column: Int = 0) =
            IllegalStateException("Couldn't read row $row, col $column from CursorWindow. Make sure the Cursor is")

        assertNull(nullIfTooLong<String> { throw failure(0) })
        assertNull(nullIfTooLong<String> { throw failure(0, column = 3) })
        assertNull(nullIfTooLong<String> { throw CursorIndexOutOfBoundsException(-1, 1) })
        // An empty cursor means the note is missing, and a longer one isn't a read of one note.
        for (size in listOf(0, 2)) {
            assertThrows(CursorIndexOutOfBoundsException::class.java) {
                nullIfTooLong<String> { throw CursorIndexOutOfBoundsException(-1, size) }
            }
        }
        assertThrows(IllegalStateException::class.java) { nullIfTooLong<String> { throw failure(12) } }
        assertFalse(SQLiteBlobTooBigException().isCausedByChangedRows())
    }

    @Test
    fun aNoteWithoutASyncedCopyStillOpensFromItsRow() = runBlocking {
        save("unsynced", JSONObject().put("content", "Title\nBody"), ghost = false)

        val result = repository.search(
            NoteSearchRequest(NoteFilter.AllNotes, null, SortOrder.MODIFIED_DESC, pinnedFirst = true)
        ) as NoteQueryResult.Notes

        result.cursor.use { cursor ->
            cursor.moveToFirst()
            val note = cursor.getObject()
            assertNotNull(note)
            assertEquals("Body", note.contentPreview)
        }
    }

    // How many rows the first window holds, and how many there are.
    private suspend fun window(repository: SimperiumNotesRepository, request: NoteSearchRequest): Pair<Int, Int> {
        val cursor = (repository.search(request) as NoteQueryResult.Notes).cursor
        return cursor.use {
            var inner: Cursor = cursor
            while (inner is CursorWrapper) inner = inner.wrappedCursor
            cursor.moveToFirst()
            (inner as AbstractWindowedCursor).window.numRows to cursor.count
        }
    }

    private suspend fun read(repository: SimperiumNotesRepository, request: NoteSearchRequest): List<NoteListItem> {
        val result = repository.search(request) as NoteQueryResult.Notes
        return viewModel.readCursorItems(result.cursor).map(::withoutReadingTime)
    }

    private fun List<NoteListItem>.byKey() = associateBy { it.simperiumKey }

    // A note with neither date reads as made and changed at the moment it is read.
    private fun withoutReadingTime(item: NoteListItem): NoteListItem {
        val json = notes.getValue(item.simperiumKey)
        return if (json.has("creationDate") || json.has("modificationDate")) {
            item
        } else {
            item.copy(creationDateMillis = null, modificationDateMillis = null)
        }
    }

    private fun plainReading(request: NoteSearchRequest): List<NoteListItem> {
        val (tag, isPrefix) = searchedTag(request)
        val schema = Note.Schema()
        return notes.map { (key, data) -> schema.buildWithDefaults(key, JSONObject(data.toString())) }
            .filter { note ->
                when (val filter = request.filter) {
                    NoteFilter.AllNotes -> !note.isDeleted
                    NoteFilter.Trash -> note.isDeleted
                    NoteFilter.Untagged -> !note.isDeleted && note.tags.isEmpty()
                    is NoteFilter.InTag -> !note.isDeleted && filter.tagName in note.tags
                }
            }
            .filter { note ->
                tag == null || note.tags.any { if (isPrefix) it.startsWith(tag, true) else it.equals(tag, true) }
            }
            .map { note ->
                NoteListItem(
                    simperiumKey = note.simperiumKey,
                    title = note.title,
                    contentPreview = note.contentPreview,
                    matchedTitle = null,
                    matchedContent = null,
                    matchOffsets = null,
                    hasMatchColumns = false,
                    creationDateMillis = date(note.simperiumKey, "creationDate", "modificationDate"),
                    modificationDateMillis = date(note.simperiumKey, "modificationDate", "creationDate"),
                    isPinned = note.isPinned,
                    isPublished = note.publishedUrl.isNotEmpty(),
                    hasCollaborators = note.hasCollaborators(),
                    isDeleted = note.isDeleted,
                    isMarkdownEnabled = note.isMarkdownEnabled,
                    isPreviewEnabled = note.isPreviewEnabled,
                )
            }
            .map(::withoutReadingTime)
    }

    private fun searchedTag(request: NoteSearchRequest): Pair<String?, Boolean> =
        request.rawSearch?.removePrefix(SearchQueryBuilder.TAG_PREFIX) to request.isLastTagPrefix

    // As Simperium indexes a date: the other one for a missing one, and 0 for neither.
    private fun date(key: String, first: String, second: String): Long {
        val json = notes.getValue(key)
        val seconds = json.optString(first).ifEmpty { json.optString(second) }
        return seconds.toBigDecimalOrNull()?.movePointRight(3)?.toLong() ?: 0L
    }

    // Notes that are equal by everything sorted on can be in any order, which the query with data settles.
    private fun assertInOrder(message: String, request: NoteSearchRequest, keys: List<String>) {
        val bySort = Comparator<String> { a, b ->
            when (request.sort) {
                SortOrder.MODIFIED_DESC, SortOrder.MODIFIED_ASC ->
                    date(a, "modificationDate", "creationDate")
                        .compareTo(date(b, "modificationDate", "creationDate"))
                SortOrder.CREATED_DESC, SortOrder.CREATED_ASC ->
                    date(a, "creationDate", "modificationDate")
                        .compareTo(date(b, "creationDate", "modificationDate"))
                // SQLite compares the bytes, which for these characters is the order of the code points.
                SortOrder.CONTENT_ASC, SortOrder.CONTENT_DESC ->
                    notes.getValue(a).optString("content").compareTo(notes.getValue(b).optString("content"))
            }
        }
        val ascending = request.sort in listOf(SortOrder.MODIFIED_ASC, SortOrder.CREATED_ASC, SortOrder.CONTENT_ASC)
        val order = if (ascending) bySort else bySort.reversed()
        val pinned = Comparator<String> { a, b -> isPinned(b).compareTo(isPinned(a)) }
        val expected = if (request.pinnedFirst) pinned.then(order) else order
        for ((first, second) in keys.zipWithNext()) {
            assertEquals("$message: $first before $second", true, expected.compare(first, second) <= 0)
        }
    }

    private fun isPinned(key: String): Boolean =
        notes.getValue(key).optJSONArray("systemTags")?.let { tags ->
            (0 until tags.length()).any { tags.getString(it) == "pinned" }
        } == true

    private fun randomRequest(random: Random): NoteSearchRequest {
        val search = if (random.nextInt(5) == 0) "tag:" + TAGS[random.nextInt(2)] else null
        return NoteSearchRequest(
            filter = listOf(
                NoteFilter.AllNotes,
                NoteFilter.AllNotes,
                NoteFilter.Trash,
                NoteFilter.Untagged,
                NoteFilter.InTag(TAGS[random.nextInt(TAGS.size)]),
            )[random.nextInt(5)],
            rawSearch = search,
            sort = SortOrder.values()[random.nextInt(SortOrder.values().size)],
            pinnedFirst = random.nextBoolean(),
            isLastTagPrefix = search != null && random.nextBoolean(),
        )
    }

    private fun storeLibrary(random: Random, size: Int) {
        notes.clear()
        store.reset()
        database.delete("ghosts", null, null)
        database.beginTransaction()
        repeat(size) { index -> save("note$index", json(random), random) }
        database.setTransactionSuccessful()
        database.endTransaction()
    }

    private fun json(random: Random): JSONObject {
        fun <T> some(values: List<T>, chance: Int) = JSONArray(values.filter { random.nextInt(chance) == 0 })
        fun date() = 1_600_000_000 + if (random.nextBoolean()) random.nextInt(4) else random.nextInt(100_000_000)
        val content = buildString {
            repeat(random.nextInt(4)) { append(WORDS[random.nextInt(WORDS.size)]) }
        }
        val json = JSONObject().put("content", content)
        if (random.nextInt(8) != 0) json.put("creationDate", date())
        if (random.nextInt(8) != 0) json.put("modificationDate", date())
        if (random.nextInt(6) != 0) json.put("deleted", random.nextInt(5) == 0)
        if (random.nextInt(4) != 0) json.put("tags", some(TAGS, 4))
        if (random.nextInt(4) != 0) {
            json.put("systemTags", some(listOf("pinned", "markdown", "preview", "published"), 3))
        }
        if (random.nextInt(4) != 0) json.put("publishURL", if (random.nextInt(3) == 0) "abc123" else "")
        return json
    }

    // Some as an update leaves them until Simperium indexes them again, and some without a synced copy.
    private fun save(key: String, json: JSONObject, random: Random) =
        save(key, json, ghost = random.nextInt(10) != 0, isIndexedByNow = random.nextInt(3) != 0)

    private fun save(key: String, json: JSONObject, ghost: Boolean, isIndexedByNow: Boolean = true) {
        notes[key] = json
        val schema = Note.Schema()
        val note = schema.buildWithDefaults(key, JSONObject(json.toString()))
        val indexes = schema.indexesFor(note).filter { isIndexedByNow || it.name !in LATER_INDEXES }
        store.save(note, key, note.properties.toString(), indexes)
        if (ghost) {
            database.execSQL(
                "INSERT INTO ghosts (bucketName, simperiumKey, version, payload) VALUES (?, ?, 1, ?)",
                arrayOf(Note.BUCKET_NAME, key, note.properties.toString()),
            )
        }
    }

    companion object {
        private const val LIBRARIES = 150
        private const val REQUESTS_PER_LIBRARY = 8
        private const val LONG_LIST = 1500
        private val TAGS = listOf("work", "Work", "workshop", "été", "a b", "friend@example.com")
        private val WORDS = listOf("Title", "title", "\n", "\n", " ", "- [ ] ", "# ", "é", "漢", "100%", "_", "")
        private val LATER_INDEXES = setOf("hasCollaborators", "published", "markdown", "preview")
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
