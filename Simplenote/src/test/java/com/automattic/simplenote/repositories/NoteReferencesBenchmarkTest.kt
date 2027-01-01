package com.automattic.simplenote.repositories

import android.app.Application
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import com.simperium.android.SearchStatements
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.measureNanoTime

/**
 * Robolectric SQLite verification and benchmark for [SimperiumNotesRepository.referencesTo]:
 * confirms `note_ft` full-text index usage via `EXPLAIN QUERY PLAN`, literal link verification,
 * SQLite cancellation, and latency improvement over legacy `Note.search` leading-wildcard `LIKE`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoteReferencesBenchmarkTest {
    private val executedSql = mutableListOf<String>()
    private lateinit var database: SQLiteDatabase
    private lateinit var fixture: NotesBucketFixture
    private lateinit var statements: SearchStatements<Note>
    private lateinit var repository: SimperiumNotesRepository

    @Before
    fun setUp() {
        database = SQLiteDatabase.create { _, driver, editTable, query ->
            executedSql.add(query.toString().substringAfter(": "))
            SQLiteCursor(driver, editTable, query)
        }
        fixture = NotesBucketFixture(database)
        fixture.pool.holds = false
        statements = SearchStatements(database, Note.BUCKET_NAME, Note.Schema())
        repository = SimperiumNotesRepository(
            fixture.bucket,
            SearchQueryBuilder(),
            Dispatchers.IO,
            NoteSearchDatabase { statements },
        )

        val filler = "Quarterly architecture notes, action items, and project context. ".repeat(32)
        database.beginTransaction()
        try {
            for (index in 0 until NOTE_COUNT) {
                add("filler-$index", "Note $index\n$filler")
            }
            add("ref-single", "Single ref\nSee $TARGET_LINK for details\n$filler")
            add("ref-double", "Double ref\nFirst $TARGET_LINK and second $TARGET_LINK\n$filler")
            add("ref-deleted", "Deleted ref\n$TARGET_LINK") { isDeleted = true }
            add("false-positive-fts", "Punctuation\nsimplenote note $TARGET_KEY\n$filler")
            add("false-positive-regex", "Regex dot\n${SIMPLENOTE_LINK_PREFIX}targetXnote-42\n$filler")
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        executedSql.clear()
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun referencesToUsesNoteFtIndexAndNotLikeScan() = runBlocking {
        val references = repository.referencesTo(TARGET_KEY)

        assertEquals(mapOf("ref-single" to 1, "ref-double" to 2), references.associate { it.key to it.count })

        val matchStatements = executedSql.filter { "MATCH" in it }
        assertEquals("Expected one FTS MATCH statement, saw: $executedSql", 1, matchStatements.size)
        assertFalse(
            "referencesTo must not fall back to LIKE scanning: $executedSql",
            executedSql.any { "LIKE" in it }
        )

        val statement = matchStatements.single()
        val plan = explainQueryPlan(statement)
        println("EXPLAIN QUERY PLAN for referencesTo: $plan")
        assertTrue(
            "Expected EXPLAIN QUERY PLAN to use note_ft virtual table index, got $plan for $statement",
            plan.any { it.contains("note_ft") }
        )
    }

    @Test
    fun referencesToHandlesSpecialCharactersAndEmbeddedQuotesInSqlite() = runBlocking {
        val specialKey = "key.1-a%20@b"
        val quoteKey = "quote\"key"
        add("special-hit", "Special\n$SIMPLENOTE_LINK_PREFIX$specialKey")
        add("special-miss", "Special miss\n${SIMPLENOTE_LINK_PREFIX}keyX1-a%20@b")
        add("quote-hit", "Quoted\n$SIMPLENOTE_LINK_PREFIX$quoteKey")

        val specialRefs = repository.referencesTo(specialKey)
        val quoteRefs = repository.referencesTo(quoteKey)

        assertEquals(mapOf("special-hit" to 1), specialRefs.associate { it.key to it.count })
        assertEquals(mapOf("quote-hit" to 1), quoteRefs.associate { it.key to it.count })
    }

    @Test
    fun referencesToFindsBareLinksThatTouchOtherLetters() = runBlocking {
        val key = "0f3a-77bc"
        val link = SIMPLENOTE_LINK_PREFIX + key
        add("japanese-before", "Before\n\u898b\u3066$link")
        add("japanese-after", "After\n$link\u3092\u898b\u3066")
        add("latin-around", "Around\nsee${link}now")

        val references = repository.referencesTo(key)

        assertEquals(
            mapOf("japanese-before" to 1, "japanese-after" to 1, "latin-around" to 1),
            references.associate { it.key to it.count }
        )
    }

    @Test
    fun referencesToWithNoteFtIsFasterThanLegacyLikeScan() = runBlocking {
        // Warmup SQLite page cache and JVM JIT.
        repeat(WARMUP_ITERATIONS) {
            runLegacyLikeReferences(TARGET_KEY)
            repository.referencesTo(TARGET_KEY)
        }

        var baselineRefs: Map<String, Int> = emptyMap()
        var optimizedRefs: Map<String, Int> = emptyMap()
        var baselineNs = Long.MAX_VALUE
        var optimizedNs = Long.MAX_VALUE
        repeat(MEASURED_ITERATIONS) {
            baselineNs = minOf(
                baselineNs,
                measureNanoTime { baselineRefs = runLegacyLikeReferences(TARGET_KEY) }
            )
            optimizedNs = minOf(
                optimizedNs,
                measureNanoTime {
                    optimizedRefs = repository.referencesTo(TARGET_KEY).associate { it.key to it.count }
                }
            )
        }

        val baselineMs = baselineNs / 1_000_000.0
        val optimizedMs = optimizedNs / 1_000_000.0
        val speedup = baselineMs / optimizedMs.coerceAtLeast(0.001)
        println(
            "NoteReferencesBenchmark ($NOTE_COUNT notes x ~2 KB): " +
                "baseline(LIKE)=${"%.2f".format(baselineMs)} ms, " +
                "optimized(note_ft)=${"%.2f".format(optimizedMs)} ms, " +
                "speedup=${"%.2f".format(speedup)}x"
        )

        assertEquals(mapOf("ref-single" to 1, "ref-double" to 2), optimizedRefs)
        assertEquals(optimizedRefs, baselineRefs)
        assertTrue(
            "Expected FTS query (${"%.2f".format(optimizedMs)} ms) to be faster than " +
                "legacy LIKE scan (${"%.2f".format(baselineMs)} ms)",
            optimizedMs < baselineMs
        )
    }

    @Test
    fun referencesToCancellingCoroutineCancelsSignal() = runBlocking {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val capturedSignal = AtomicReference<CancellationSignal>()
        val mockStatements = mock<SearchStatements<Note>>()
        whenever(mockStatements.allRows(any(), any())).thenAnswer { invocation ->
            val signal = invocation.getArgument<CancellationSignal>(1)
            capturedSignal.set(signal)
            signal.setOnCancelListener { cancelled.countDown() }
            started.countDown()
            assertTrue(cancelled.await(5, TimeUnit.SECONDS))
            throw OperationCanceledException()
        }
        val cancellable = SimperiumNotesRepository(
            fixture.bucket,
            SearchQueryBuilder(),
            Dispatchers.IO,
            NoteSearchDatabase { mockStatements },
        )

        val job = launch(Dispatchers.Default) { cancellable.referencesTo(TARGET_KEY) }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancel()
        withTimeout(5_000) { job.join() }

        assertTrue(capturedSignal.get().isCanceled)
    }

    @Test
    fun referencesToCancelsInFlightSqliteStatement() = runBlocking {
        val started = CountDownLatch(1)
        val cancellable = SimperiumNotesRepository(
            fixture.bucket,
            SearchQueryBuilder(),
            Dispatchers.IO,
            NoteSearchDatabase { statements.also { started.countDown() } },
        )
        database.beginTransaction()
        try {
            val read = launch(Dispatchers.Default) { cancellable.referencesTo(TARGET_KEY) }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            read.cancel()
            withTimeout(10_000) { read.join() }
        } finally {
            database.endTransaction()
        }
    }

    private fun runLegacyLikeReferences(key: String): Map<String, Int> {
        val link = SIMPLENOTE_LINK_PREFIX + key
        return Note.search(fixture.bucket, link).execute().use { cursor ->
            val counts = LinkedHashMap<String, Int>()
            while (cursor.moveToNext()) {
                val note = cursor.getObject() ?: continue
                val count = Regex(link).findAll(note.content).count()
                if (count > 0 && note.content.contains(link)) {
                    counts[note.simperiumKey] = count
                }
            }
            counts
        }
    }

    private fun explainQueryPlan(statement: String): List<String> =
        database.rawQuery("EXPLAIN QUERY PLAN $statement", null).use { cursor ->
            val detail = cursor.getColumnIndexOrThrow("detail")
            buildList {
                while (cursor.moveToNext()) {
                    add(cursor.getString(detail))
                }
            }
        }

    private fun add(key: String, content: String, change: Note.() -> Unit = {}) {
        fixture.addSyncedNote(key, content) {
            creationDate = Calendar.getInstance()
            modificationDate = creationDate
            change()
        }
    }

    companion object {
        private const val NOTE_COUNT = 2_000
        private const val WARMUP_ITERATIONS = 3
        private const val MEASURED_ITERATIONS = 10
        private const val TARGET_KEY = "target.note-42"
        private const val TARGET_LINK = SIMPLENOTE_LINK_PREFIX + TARGET_KEY
    }
}
