package com.automattic.simplenote.repositories

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.simperium.android.GuardedAndroidClient
import com.simperium.android.PersistentStore
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.User
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

/**
 * Benchmarks baseline [SimperiumTagsRepository.allTags] note-cursor deserialization against the SQLite
 * index aggregate query on 1,000 synthetic notes with 10 KB bodies in a real [PersistentStore].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SqliteTagNoteCountBenchmarkTest {
    private lateinit var database: SQLiteDatabase
    private lateinit var noteDeserializations: AtomicInteger
    private lateinit var notesBucket: Bucket<Note>
    private lateinit var tagsBucket: Bucket<Tag>
    private lateinit var sqliteRepository: SimperiumTagsRepository
    private lateinit var baselineRepository: SimperiumTagsRepository

    @Before
    fun setUp() {
        database = SQLiteDatabase.create(null)
        val persistentStore = PersistentStore(database)
        val ghosts = mock<GhostStorageProvider> {
            on { getGhost(any(), any()) } doAnswer { Ghost(it.getArgument<String>(1)) }
        }
        val directExecutor = Executor { it.run() }

        noteDeserializations = AtomicInteger(0)
        val noteSchema = CountingNoteSchema(noteDeserializations)
        val notesStore = persistentStore.createStore(Note.BUCKET_NAME, noteSchema)
        notesBucket = Bucket(directExecutor, Note.BUCKET_NAME, noteSchema, User(), notesStore, ghosts)
        notesBucket.setChannel(mock())
        notesStore.prepare(notesBucket)

        val tagSchema = Tag.Schema()
        val tagsStore = persistentStore.createStore(tagSchema.remoteName, tagSchema)
        tagsBucket = Bucket(directExecutor, tagSchema.remoteName, tagSchema, User(), tagsStore, ghosts)
        tagsBucket.setChannel(mock())
        tagsStore.prepare(tagsBucket)

        val reader = TagNoteCountReader { targetTagNames ->
            GuardedAndroidClient.countDistinctKeysByIndexValue(
                database,
                Note.BUCKET_NAME,
                Note.TAGS_PROPERTY,
                targetTagNames,
            )
        }
        sqliteRepository = SimperiumTagsRepository(tagsBucket, notesBucket, Dispatchers.Unconfined, reader)
        baselineRepository = SimperiumTagsRepository(tagsBucket, notesBucket, Dispatchers.Unconfined)
    }

    @Test
    fun benchmarkSqliteAggregationVsBaselineNoteDeserializationOn1000NotesWith10KbBodies() = runTest {
        val regularTagCount = 90
        val collaboratorTagCount = 10
        val noteCount = 1_000
        val regularTagNames = (0 until regularTagCount).map { "tag%03d".format(it) }
        val collaboratorTagNames = (0 until collaboratorTagCount).map { "collab%03d@example.com".format(it) }
        val body10Kb = "x".repeat(10_240)

        database.beginTransaction()
        try {
            for (tagName in regularTagNames + collaboratorTagNames) {
                val tag = tagsBucket.newObject(tagName)
                tag.name = tagName
                tag.save()
            }
            for (i in 0 until noteCount) {
                val note = notesBucket.newObject("note-$i")
                note.content = "Title $i\n$body10Kb"
                note.tags = if (i % 20 == 0) {
                    emptyList()
                } else {
                    val primary = regularTagNames[i % regularTagCount]
                    val secondary = regularTagNames[(i * 7 + 3) % regularTagCount]
                    listOf(primary, secondary, primary, collaboratorTagNames[i % collaboratorTagCount])
                }
                note.isDeleted = i % 10 == 0
                note.save()
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }

        // Warm-up both paths
        val warmupBaseline = baselineRepository.allTags().map { it.tag.name to it.noteCount }
        val warmupSqlite = sqliteRepository.allTags().map { it.tag.name to it.noteCount }
        assertEquals(warmupBaseline, warmupSqlite)

        val iterations = 5

        noteDeserializations.set(0)
        var baselineResult: List<Pair<String, Int>> = emptyList()
        val baselineNanos = measureNanoTime {
            repeat(iterations) {
                baselineResult = baselineRepository.allTags().map { it.tag.name to it.noteCount }
            }
        }
        val baselineDeserializations = noteDeserializations.get()

        noteDeserializations.set(0)
        var sqliteResult: List<Pair<String, Int>> = emptyList()
        val sqliteNanos = measureNanoTime {
            repeat(iterations) {
                sqliteResult = sqliteRepository.allTags().map { it.tag.name to it.noteCount }
            }
        }
        val sqliteDeserializations = noteDeserializations.get()

        assertEquals(regularTagCount, sqliteResult.size)
        assertEquals(baselineResult, sqliteResult)
        assertEquals(noteCount * iterations, baselineDeserializations)
        assertEquals(0, sqliteDeserializations)
        assertTrue(
            "Expected SQLite aggregation (${sqliteNanos / 1_000_000.0} ms) to beat baseline " +
                "(${baselineNanos / 1_000_000.0} ms)",
            sqliteNanos < baselineNanos,
        )

        val baselineAvgMs = (baselineNanos / iterations) / 1_000_000.0
        val sqliteAvgMs = (sqliteNanos / iterations) / 1_000_000.0
        val speedup = baselineNanos.toDouble() / sqliteNanos.toDouble()
        println(
            "BENCHMARK_RESULT sqliteTagCounts: notes=$noteCount bodyBytes=10240 " +
                "baselineAvgMs=${"%.3f".format(baselineAvgMs)} baselineDeserializations=$baselineDeserializations " +
                "sqliteAvgMs=${"%.3f".format(sqliteAvgMs)} sqliteDeserializations=$sqliteDeserializations " +
                "speedup=${"%.2f".format(speedup)}x",
        )
    }
}
