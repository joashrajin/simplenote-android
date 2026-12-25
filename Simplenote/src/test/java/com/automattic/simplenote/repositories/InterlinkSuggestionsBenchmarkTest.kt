package com.automattic.simplenote.repositories

import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SortOrder
import com.simperium.android.SearchStatements
import com.simperium.client.Bucket
import com.simperium.client.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.system.measureNanoTime

/**
 * Reproducible Robolectric SQLite benchmark comparing legacy unbounded `query.execute()`
 * (selecting full `objects.data` payloads) against bounded, projected
 * [SimperiumNotesRepository.interlinkSuggestions] over 400 notes with 16 KB bodies.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InterlinkSuggestionsBenchmarkTest {
    private lateinit var bucket: Bucket<Note>
    private lateinit var database: SQLiteDatabase
    private lateinit var repository: SimperiumNotesRepository

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        bucket = application.mBuckets.notes
        database = application.openOrCreateDatabase("simperium-store", 0, null)
        repository = SimperiumNotesRepository(
            bucket,
            SearchQueryBuilder(),
            Dispatchers.IO,
            NoteSearchDatabase { SearchStatements(database, Note.BUCKET_NAME, Note.Schema()) },
        )

        val body = "Detailed project notes with repeated content for realistic body size. ".repeat(240)
        for (index in 0 until NOTE_COUNT) {
            val note = bucket.newObject("bench-%04d".format(index))
            note.content = "Project Note $index\n$body"
            note.isPinned = index % 25 == 0
            note.modificationDate = Calendar.getInstance().apply {
                timeInMillis = BASE_TIME_MS - TimeUnit.MINUTES.toMillis(index.toLong())
            }
            note.save()
        }
        waitUntil("benchmark notes are stored") { bucket.count() == NOTE_COUNT }
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun boundedProjectedInterlinkQueryIsFasterAndReadsBoundedRows() = runBlocking {
        // Warmup SQLite page cache and JVM JIT.
        repeat(WARMUP_ITERATIONS) {
            runLegacyUnboundedQuery("Project")
            runOptimizedInterlinkQuery("Project")
        }

        // In turns, and the fastest run of each: a pause of the machine only makes single runs slower.
        var baselineRows = 0
        var optimizedRows = 0
        var baselineNs = Long.MAX_VALUE
        var optimizedNs = Long.MAX_VALUE
        repeat(MEASURED_ITERATIONS) {
            baselineNs = minOf(baselineNs, measureNanoTime { baselineRows = runLegacyUnboundedQuery("Project") })
            optimizedNs = minOf(optimizedNs, measureNanoTime { optimizedRows = runOptimizedInterlinkQuery("Project") })
        }
        val baselineMs = baselineNs / 1_000_000.0
        val optimizedMs = optimizedNs / 1_000_000.0

        val speedup = baselineMs / optimizedMs.coerceAtLeast(0.001)
        println(
            "InterlinkSuggestionsBenchmark ($NOTE_COUNT notes x ~16 KB): " +
                "baseline=${"%.2f".format(baselineMs)} ms ($baselineRows rows), " +
                "optimized=${"%.2f".format(optimizedMs)} ms ($optimizedRows rows), " +
                "speedup=${"%.2f".format(speedup)}x"
        )

        assertEquals(NOTE_COUNT, baselineRows)
        assertEquals(SimperiumNotesRepository.INTERLINK_SUGGESTIONS_LIMIT, optimizedRows)
        assertTrue(
            "Expected optimized query (${"%.2f".format(optimizedMs)} ms) to be faster than " +
                "unbounded baseline (${"%.2f".format(baselineMs)} ms)",
            optimizedMs < baselineMs
        )
    }

    private fun runLegacyUnboundedQuery(titleFilter: String): Int {
        val query = bucket.query()
        query.include(Note.PINNED_INDEX_NAME)
        query.include(Note.TITLE_INDEX_NAME)
        query.where(Note.DELETED_PROPERTY, Query.ComparisonType.NOT_EQUAL_TO, true)
        query.where(Note.TITLE_INDEX_NAME, Query.ComparisonType.LIKE, "%$titleFilter%")
        query.order(Note.PINNED_INDEX_NAME, Query.SortType.DESCENDING)
        query.order(Note.MODIFIED_INDEX_NAME, Query.SortType.DESCENDING)
        return query.execute().use { cursor ->
            val count = cursor.count
            val titleCol = cursor.getColumnIndexOrThrow(Note.TITLE_INDEX_NAME)
            val keyCol = cursor.getColumnIndexOrThrow(Note.KEY_PROPERTY)
            if (cursor.moveToFirst()) {
                cursor.getString(titleCol)
                cursor.getString(keyCol)
            }
            count
        }
    }

    private suspend fun runOptimizedInterlinkQuery(titleFilter: String): Int {
        val result = repository.interlinkSuggestions(titleFilter, SortOrder.MODIFIED_DESC) as NoteQueryResult.Notes
        return result.cursor.use { cursor ->
            val count = cursor.count
            val titleCol = cursor.getColumnIndexOrThrow(Note.TITLE_INDEX_NAME)
            val keyCol = cursor.getColumnIndexOrThrow(Note.KEY_PROPERTY)
            if (cursor.moveToFirst()) {
                cursor.getString(titleCol)
                cursor.getString(keyCol)
            }
            count
        }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!condition()) {
            assertTrue("Never saw $what", System.nanoTime() < deadline)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    companion object {
        private const val NOTE_COUNT = 400
        private const val WARMUP_ITERATIONS = 3
        private const val MEASURED_ITERATIONS = 10
        private const val BASE_TIME_MS = 1_700_000_000_000L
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
