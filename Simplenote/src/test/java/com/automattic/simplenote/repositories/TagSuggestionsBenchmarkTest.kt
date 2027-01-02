package com.automattic.simplenote.repositories

import android.database.Cursor
import android.database.CursorWrapper
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.simperium.client.Bucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

/**
 * Reproducible Robolectric SQLite benchmark comparing the legacy un-debounced 5-keystroke tag
 * suggestion sequence (with unbounded `notesBucket.query().execute()` + unfiltered `GROUP BY`)
 * against the debounced [NoteListViewModel] + filtered [SimperiumTagsRepository.suggestTags] path
 * over 500 tags and 1,000 notes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TagSuggestionsBenchmarkTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(StandardTestDispatcher())

    private lateinit var database: SQLiteDatabase
    private lateinit var tagsBucket: Bucket<Tag>
    private lateinit var notesBucket: Bucket<Note>
    private val sqlQueryCount = AtomicInteger(0)

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        tagsBucket = application.mBuckets.tags
        notesBucket = application.mBuckets.notes
        database = application.openOrCreateDatabase("simperium-store", 0) { _, driver, editTable, query ->
            sqlQueryCount.incrementAndGet()
            SQLiteCursor(driver, editTable, query)
        }

        database.beginTransaction()
        try {
            for (i in 0 until TAG_COUNT) {
                val name = if (i < 10) "project-%02d".format(i) else "topic-%03d".format(i)
                database.execSQL(
                    "INSERT INTO objects (bucket, key, data) VALUES ('tag', ?, ?)",
                    arrayOf(name, "{\"name\":\"$name\"}"),
                )
                database.execSQL(
                    "INSERT INTO indexes (bucket, key, name, value) VALUES ('tag', ?, 'name', ?)",
                    arrayOf(name, name),
                )
            }
            for (i in 0 until NOTE_COUNT) {
                val noteKey = "note-%04d".format(i)
                database.execSQL(
                    "INSERT INTO objects (bucket, key, data) VALUES ('note', ?, '{}')",
                    arrayOf(noteKey),
                )
                if (i % 10 == 0) {
                    database.execSQL(
                        "INSERT INTO indexes (bucket, key, name, value) VALUES ('note', ?, 'deleted', 1)",
                        arrayOf(noteKey),
                    )
                }
                val tags = listOf(
                    if (i % 20 < 10) {
                        "project-%02d".format(i % 10)
                    } else {
                        "topic-%03d".format(10 + (i % (TAG_COUNT - 10)))
                    },
                    "topic-%03d".format(10 + ((i * 7 + 3) % (TAG_COUNT - 10))),
                    "topic-%03d".format(10 + ((i * 13 + 11) % (TAG_COUNT - 10))),
                )
                for (tag in tags) {
                    database.execSQL(
                        "INSERT INTO indexes (bucket, key, name, value) VALUES ('note', ?, 'tags', ?)",
                        arrayOf(noteKey, tag),
                    )
                }
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun debouncedFilteredTagSuggestionsRunFewerQueriesAndAreFaster() = runBlocking {
        val recordingTagsBucket = spy(tagsBucket)
        doAnswer { invocation ->
            val query = invocation.getArgument<com.simperium.client.Query<Tag>>(0)
            val like = query.conditions.firstOrNull {
                it.key == Tag.NAME_PROPERTY && it.comparisonType == com.simperium.client.Query.ComparisonType.LIKE
            }?.subject?.toString()
            val raw = if (like != null) {
                database.rawQuery(
                    "SELECT key, value AS name FROM indexes WHERE bucket = 'tag' AND name = 'name' AND value LIKE ?",
                    arrayOf(like),
                )
            } else {
                database.rawQuery(
                    "SELECT key, value AS name FROM indexes WHERE bucket = 'tag' AND name = 'name'",
                    null,
                )
            }
            RecordingTagCursor(raw)
        }.whenever(recordingTagsBucket).searchObjects(any())

        val repository = SimperiumTagsRepository(
            recordingTagsBucket,
            notesBucket,
            coroutinesTestRule.testDispatcher,
        )
        val viewModel = NoteListViewModel(
            NoOpNotesRepository(),
            NoOpPreferencesRepository(),
            repository,
            coroutinesTestRule.testDispatcher,
        )

        val keystrokes = listOf("p", "pr", "pro", "proj", "proje")

        // Warmup SQLite page cache and JVM JIT.
        repeat(WARMUP_ITERATIONS) {
            runLegacyFiveKeystrokeSequence(keystrokes)
            runOptimizedFiveKeystrokeSequence(viewModel, keystrokes)
        }

        var baselineQueries = 0
        var optimizedQueries = 0
        var baselineResult = emptyList<String>()
        var optimizedResult = emptyList<String>()
        var baselineNs = Long.MAX_VALUE
        var optimizedNs = Long.MAX_VALUE

        repeat(MEASURED_ITERATIONS) {
            sqlQueryCount.set(0)
            baselineNs = minOf(
                baselineNs,
                measureNanoTime { baselineResult = runLegacyFiveKeystrokeSequence(keystrokes) },
            )
            baselineQueries = sqlQueryCount.get()

            sqlQueryCount.set(0)
            optimizedNs = minOf(
                optimizedNs,
                measureNanoTime { optimizedResult = runOptimizedFiveKeystrokeSequence(viewModel, keystrokes) },
            )
            optimizedQueries = sqlQueryCount.get()
        }

        val baselineMs = baselineNs / 1_000_000.0
        val optimizedMs = optimizedNs / 1_000_000.0
        val speedup = baselineMs / optimizedMs.coerceAtLeast(0.001)

        println(
            "TagSuggestionsBenchmark ($TAG_COUNT tags, $NOTE_COUNT notes, ${keystrokes.size} keystrokes): " +
                "baseline=${"%.2f".format(baselineMs)} ms ($baselineQueries SQLite queries), " +
                "optimized=${"%.2f".format(optimizedMs)} ms ($optimizedQueries SQLite queries), " +
                "speedup=${"%.2f".format(speedup)}x",
        )

        assertEquals(baselineResult, optimizedResult)
        assertTrue(
            "Expected fewer SQLite queries ($optimizedQueries < $baselineQueries)",
            optimizedQueries < baselineQueries,
        )
        assertTrue(
            "Expected lower latency (${"%.2f".format(optimizedMs)} ms < ${"%.2f".format(baselineMs)} ms)",
            optimizedMs < baselineMs,
        )
    }

    private fun runLegacyFiveKeystrokeSequence(keystrokes: List<String>): List<String> {
        var lastResult = emptyList<String>()
        for (query in keystrokes) {
            val names = database.rawQuery(
                "SELECT value FROM indexes WHERE bucket = 'tag' AND name = 'name' AND value LIKE ?",
                arrayOf("%$query%"),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(cursor.getString(0))
                    }
                }
            }
            if (names.isEmpty()) {
                lastResult = emptyList()
                continue
            }
            // Legacy path opened an unbounded notes query to unwrap the database handle.
            database.rawQuery("SELECT key, data FROM objects WHERE bucket = 'note'", null).use { it.count }
            val targetTagNames = names.toSet()
            val counts = HashMap<String, Int>(targetTagNames.size)
            database.rawQuery(
                "SELECT value, COUNT(DISTINCT key) FROM indexes WHERE bucket = ? AND name = ? " +
                    "AND key IN (SELECT key FROM objects WHERE bucket = ?) " +
                    "AND key NOT IN (SELECT key FROM indexes WHERE bucket = ? AND name = ? AND value = 1) " +
                    "GROUP BY value",
                arrayOf(
                    Note.BUCKET_NAME,
                    Note.TAGS_PROPERTY,
                    Note.BUCKET_NAME,
                    Note.BUCKET_NAME,
                    Note.DELETED_PROPERTY,
                ),
            ).use { rows ->
                while (rows.moveToNext()) {
                    val tagName = rows.getString(0)
                    if (tagName in targetTagNames) {
                        counts[tagName] = rows.getInt(1)
                    }
                }
            }
            lastResult = names.sortedByDescending { name -> counts[name] ?: 0 }
        }
        return lastResult
    }

    private fun runOptimizedFiveKeystrokeSequence(
        viewModel: NoteListViewModel,
        keystrokes: List<String>,
    ): List<String> {
        val scheduler = coroutinesTestRule.testDispatcher.scheduler
        for (query in keystrokes) {
            viewModel.searchNotes(query, isSubmit = false)
            scheduler.advanceTimeBy(25)
            scheduler.runCurrent()
        }
        scheduler.advanceTimeBy(NoteListViewModel.SEARCH_DEBOUNCE_MS)
        scheduler.advanceUntilIdle()
        return requireNotNull(viewModel.suggestions.value).suggestions.mapNotNull { it.name }
    }

    private class RecordingTagCursor(private val delegate: Cursor) :
        CursorWrapper(delegate), Bucket.ObjectCursor<Tag> {
        override fun getSimperiumKey(): String = delegate.getString(0)

        override fun getObject(): Tag = Tag(getSimperiumKey()).apply { name = delegate.getString(1) }
    }

    private class NoOpNotesRepository : NotesRepository {
        override suspend fun search(request: NoteSearchRequest): NoteQueryResult = NoteQueryResult.InvalidQuery
        override suspend fun setPinned(keys: List<String>, pinned: Boolean): List<Note> = emptyList()
        override suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note> = emptyList()
        override suspend fun getNote(key: String): Note? = null
        override suspend fun trashedNoteCount(): Int = 0
        override suspend fun interlinkSuggestions(
            titleFilter: String,
            sort: SortOrder,
            excludeNoteKey: String?,
        ): NoteQueryResult = NoteQueryResult.InvalidQuery
        override suspend fun referencesTo(key: String): List<NoteReference> = emptyList()
        override suspend fun hasUnsyncedNotes(): Boolean = false
        override suspend fun allNotesForExport(): List<Note> = emptyList()
        override suspend fun createNote(content: String, key: String?): Note = Note(key ?: "noop")
        override suspend fun saveNote(note: Note) = Unit
        override suspend fun emptyTrash() = Unit
        override suspend fun permanentlyDelete(key: String) = Unit
        override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? = null
        override suspend fun setPublished(key: String, published: Boolean): Note? = null
        override suspend fun getRevisions(key: String, max: Int): RevisionsResult = RevisionsResult.Failure
        override fun noteChanges(): Flow<NoteChange> = emptyFlow()
        override fun noteForImport(content: String): Note = Note("noop")
        override fun noteForImport(exportedJson: JSONObject): Note = Note("noop")
        override fun saveImportedNote(note: Note) = Unit
    }

    private class NoOpPreferencesRepository : PreferencesRepository {
        override suspend fun isAnalyticsEnabled(): Boolean = true
        override fun setAnalyticsEnabled(enabled: Boolean) = Unit
        override fun openAnalyticsChoice(): Boolean = true
        override fun analyticsEnabledSnapshot(): Boolean = true
        override suspend fun recentSearches(): List<String> = emptyList()
        override suspend fun addRecentSearch(query: String, index: Int) = Unit
        override suspend fun removeRecentSearch(query: String): Int = -1
        override fun preferencesChanged(): Flow<Unit> = emptyFlow()
        override suspend fun sortOrder(): SortOrder = SortOrder.MODIFIED_DESC
    }

    companion object {
        private const val TAG_COUNT = 500
        private const val NOTE_COUNT = 1_000
        private const val WARMUP_ITERATIONS = 3
        private const val MEASURED_ITERATIONS = 10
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
