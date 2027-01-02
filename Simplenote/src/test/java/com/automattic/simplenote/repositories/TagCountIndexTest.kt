package com.automattic.simplenote.repositories

import android.database.CursorWrapper
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.Looper
import android.os.OperationCanceledException
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.search.SearchQueryBuilder
import com.simperium.client.Bucket
import com.simperium.client.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The tag counts come from the index of a stored database, without reading the notes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TagCountIndexTest {
    private val application: Simplenote = ApplicationProvider.getApplicationContext()
    private val notesBucket = application.mBuckets.notes
    private val tagsBucket = application.mBuckets.tags
    private var notesRead = 0
    private var tagsRead = 0

    @Test
    fun countsAreThoseOfTheNotesThemselves() = runBlocking {
        // A tag's key is not its name.
        saveTag("work", "Work")
        saveTag("home", "home")
        saveTag("unused", "unused")
        saveNote("one", listOf("Work"))
        saveNote("repeated", listOf("Work", "Work", "home"))
        saveNote("trashed", listOf("home"), isDeleted = true)
        saveNote("other-case", listOf("work"))
        saveNote("untagged", emptyList())
        saveNote("empty-name", listOf(""))
        waitForIndexedNotes(5)
        // The reindex can write the rows of a note again just after it was deleted for good.
        application.openOrCreateDatabase("simperium-store", 0, null).use { database ->
            database.execSQL("INSERT INTO indexes (bucket, key, name, value) VALUES ('note', 'gone', 'tags', 'Work')")
        }

        val items = SimperiumTagsRepository(application.mBuckets.tags, countingNotesBucket(), Dispatchers.Unconfined)
            .allTags()

        val counts = items.associate { it.tag.name to it.noteCount }
        assertEquals(mapOf("Work" to 2, "home" to 2, "unused" to 0), counts)
        assertEquals(counts, counts.mapValues { (name, _) -> walkCount(name) })
        assertEquals("notes read in full", 0, notesRead)
    }

    @Test
    fun aTagStoredAsANumberIsCounted() = runBlocking {
        saveTag("2024", "2024")
        // An imported file can hold a tag as a number, which the index then keeps as one.
        val note = notesBucket.newObject("imported")
        note.content = "imported"
        note.properties.put(Note.TAGS_PROPERTY, JSONArray().put(2024))
        note.save()
        saveNote("typed", listOf("2024"))
        waitForIndexedNotes(2)

        val items = SimperiumTagsRepository(tagsBucket, notesBucket, Dispatchers.Unconfined).allTags()

        assertEquals(mapOf("2024" to 2), items.associate { it.tag.name to it.noteCount })
    }

    @Test
    fun suggestTagsOrdersByLiveIndexCountsWithoutReadingTagsOrNotes() = runBlocking {
        saveTag("alpha", "Alpha")
        saveTag("beta", "Beta")
        saveTag("gamma", "Gamma")
        // Notes are saved after tags without re-saving existing tags.
        saveNote("one", listOf("Gamma"))
        saveNote("two", listOf("Gamma", "Alpha"))
        saveNote("three", listOf("Gamma"), isDeleted = true)
        waitForIndexedNotes(3)

        val suggestions = SimperiumTagsRepository(
            countingTagsBucket(),
            countingNotesBucket(),
            Dispatchers.Unconfined,
        ).suggestTags(SearchQueryBuilder.TAG_PREFIX)

        assertEquals(listOf("Gamma", "Alpha", "Beta"), suggestions)
        assertEquals("tags read in full", 0, tagsRead)
        assertEquals("notes read in full", 0, notesRead)
    }

    @Test
    fun suggestTagsDoesNotCountTrashedNotes() = runBlocking {
        saveTag("trashed", "Trashed")
        saveTag("used", "Used")
        saveNote("live", listOf("Used"))
        saveNote("restored", listOf("Used"), isDeleted = false)
        saveNote("trashed-1", listOf("Trashed"), isDeleted = true)
        saveNote("trashed-2", listOf("Trashed"), isDeleted = true)
        saveNote("trashed-3", listOf("Trashed"), isDeleted = true)
        waitForIndexedNotes(5)

        val suggestions = SimperiumTagsRepository(tagsBucket, countingNotesBucket(), Dispatchers.Unconfined)
            .suggestTags(SearchQueryBuilder.TAG_PREFIX)

        assertEquals(listOf("Used", "Trashed"), suggestions)
        assertEquals("notes read in full", 0, notesRead)
    }

    @Test
    fun suggestTagsFiltersTargetTagNamesInSqlAndSkipsUnboundedNotesQuery() = runBlocking {
        saveTag("alpha", "Alpha")
        saveTag("alphabet", "Alphabet")
        saveTag("beta", "Beta")
        saveTag("gamma", "Gamma")
        saveNote("n1", listOf("Alpha", "Beta"))
        saveNote("n2", listOf("Alphabet", "Gamma"))
        saveNote("n3", listOf("Alphabet"))
        waitForIndexedNotes(3)

        val statements = mutableListOf<String>()
        val recordingDb = application.openOrCreateDatabase("simperium-store", 0) { _, driver, editTable, query ->
            statements.add(query.toString().substringAfter(": "))
            SQLiteCursor(driver, editTable, query)
        }
        try {
            val spyingTagsBucket = spy(tagsBucket)
            doAnswer {
                val raw = recordingDb.rawQuery(
                    "SELECT key, value AS name FROM indexes WHERE bucket = 'tag' AND name = 'name' AND value LIKE ?",
                    arrayOf("%Alp%"),
                )
                SimpleTagCursor(raw)
            }.whenever(spyingTagsBucket).searchObjects(any())
            val spyingNotesBucket = spy(notesBucket)

            val suggestions = SimperiumTagsRepository(
                spyingTagsBucket,
                spyingNotesBucket,
                Dispatchers.Unconfined,
            ).suggestTags("Alp")

            assertEquals(listOf("Alphabet", "Alpha"), suggestions)
            verify(spyingNotesBucket, never()).searchObjects(any())
            val countStatements = statements.filter { it.contains("COUNT(DISTINCT key)") }
            assertEquals(1, countStatements.size)
            assertTrue(
                "Expected SQL to filter the values IN (?, ?), got: ${countStatements.single()}",
                countStatements.single().contains("CAST(value AS TEXT) IN (?, ?)"),
            )
        } finally {
            recordingDb.close()
        }
    }

    @Test
    fun countFromIndexChunksMoreThanFiveHundredTagsSafely() = runBlocking {
        val totalTags = SimperiumTagsRepository.TAG_COUNT_CHUNK_SIZE + 50
        val statements = mutableListOf<String>()
        val recordingDb = application.openOrCreateDatabase("simperium-store", 0) { _, driver, editTable, query ->
            statements.add(query.toString().substringAfter(": "))
            SQLiteCursor(driver, editTable, query)
        }
        try {
            recordingDb.beginTransaction()
            try {
                for (i in 0 until totalTags) {
                    val name = "tag%04d".format(i)
                    recordingDb.execSQL(
                        "INSERT INTO objects (bucket, key, data) VALUES ('tag', ?, ?)",
                        arrayOf(name, "{\"name\":\"$name\"}"),
                    )
                    recordingDb.execSQL(
                        "INSERT INTO indexes (bucket, key, name, value) VALUES ('tag', ?, 'name', ?)",
                        arrayOf(name, name),
                    )
                }
                // Give tag0000 3 notes, tag0525 (second chunk) 2 notes, and tag0010 1 note.
                val noteTagPairs = listOf(
                    "n1" to listOf("tag0000", "tag0525", "tag0010"),
                    "n2" to listOf("tag0000", "tag0525"),
                    "n3" to listOf("tag0000"),
                )
                for ((noteKey, tags) in noteTagPairs) {
                    recordingDb.execSQL(
                        "INSERT INTO objects (bucket, key, data) VALUES ('note', ?, '{}')",
                        arrayOf(noteKey),
                    )
                    for (tag in tags) {
                        recordingDb.execSQL(
                            "INSERT INTO indexes (bucket, key, name, value) VALUES ('note', ?, 'tags', ?)",
                            arrayOf(noteKey, tag),
                        )
                    }
                }
                recordingDb.setTransactionSuccessful()
            } finally {
                recordingDb.endTransaction()
            }

            statements.clear()
            val spyingTagsBucket = spy(tagsBucket)
            doAnswer {
                val raw = recordingDb.rawQuery(
                    "SELECT key, value AS name FROM indexes WHERE bucket = 'tag' AND name = 'name'",
                    null,
                )
                SimpleTagCursor(raw)
            }.whenever(spyingTagsBucket).searchObjects(any())

            val suggestions = SimperiumTagsRepository(
                spyingTagsBucket,
                notesBucket,
                Dispatchers.Unconfined,
            ).suggestTags(SearchQueryBuilder.TAG_PREFIX)

            assertEquals(totalTags, suggestions.size)
            assertEquals(listOf("tag0000", "tag0525", "tag0010"), suggestions.take(3))
            val countStatements = statements.filter { it.contains("COUNT(DISTINCT key)") }
            assertEquals("Expected 2 chunked SQL queries for $totalTags tags", 2, countStatements.size)
        } finally {
            recordingDb.close()
        }
    }

    @Test
    fun cancellingSuggestTagsTriggersCancellationSignalAndThrowsCancellationException() = runBlocking {
        saveTag("work", "Work")
        saveNote("n1", listOf("Work"))
        waitForIndexedNotes(1)

        val realDb = application.openOrCreateDatabase("simperium-store", 0, null)
        val spyingDb = spy(realDb)
        val queryStarted = CountDownLatch(1)
        val signalCancelled = CountDownLatch(1)
        val caughtException = AtomicReference<Throwable?>()

        doAnswer { invocation ->
            val signal = invocation.getArgument<CancellationSignal>(2)
            signal.setOnCancelListener { signalCancelled.countDown() }
            queryStarted.countDown()
            assertTrue(
                "Expected CancellationSignal.cancel() to be triggered",
                signalCancelled.await(10, TimeUnit.SECONDS),
            )
            signal.throwIfCanceled()
            throw AssertionError("Expected OperationCanceledException")
        }.whenever(spyingDb).rawQuery(any<String>(), anyOrNull<Array<String>>(), any<CancellationSignal>())

        try {
            val spyingTagsBucket = spy(tagsBucket)
            doAnswer {
                val raw = realDb.rawQuery(
                    "SELECT key, value AS name FROM indexes WHERE bucket = 'tag' AND name = 'name'",
                    null,
                )
                DatabaseOverrideTagCursor(raw, spyingDb)
            }.whenever(spyingTagsBucket).searchObjects(any())

            val repository = SimperiumTagsRepository(spyingTagsBucket, notesBucket, Dispatchers.IO)
            val job = launch(Dispatchers.Default) {
                try {
                    repository.suggestTags("Wor")
                } catch (throwable: Throwable) {
                    caughtException.set(throwable)
                    throw throwable
                }
            }

            assertTrue("Timed out waiting for SQLite query to start", queryStarted.await(10, TimeUnit.SECONDS))
            job.cancel()
            job.join()

            assertEquals("CancellationSignal was not cancelled", 0L, signalCancelled.count)
            val thrown = caughtException.get()
            assertTrue("Expected CancellationException, got $thrown", thrown is CancellationException)
        } finally {
            realDb.close()
        }
    }

    @Test
    fun operationCanceledExceptionFromSqliteIsConvertedToCancellationException() = runBlocking {
        saveTag("work", "Work")
        saveNote("n1", listOf("Work"))
        waitForIndexedNotes(1)

        val realDb = application.openOrCreateDatabase("simperium-store", 0, null)
        val spyingDb = spy(realDb)
        doAnswer {
            throw OperationCanceledException("cancelled in SQLite")
        }.whenever(spyingDb).rawQuery(any<String>(), anyOrNull<Array<String>>(), any<CancellationSignal>())

        try {
            val spyingTagsBucket = spy(tagsBucket)
            doAnswer {
                val raw = realDb.rawQuery(
                    "SELECT key, value AS name FROM indexes WHERE bucket = 'tag' AND name = 'name'",
                    null,
                )
                DatabaseOverrideTagCursor(raw, spyingDb)
            }.whenever(spyingTagsBucket).searchObjects(any())

            val repository = SimperiumTagsRepository(spyingTagsBucket, notesBucket, Dispatchers.IO)
            val thrown = try {
                repository.suggestTags("Wor")
                null
            } catch (throwable: Throwable) {
                throwable
            }

            assertTrue("Expected CancellationException, got $thrown", thrown is CancellationException)
            assertTrue(
                "Expected OperationCanceledException in cause chain, got $thrown",
                generateSequence(thrown) { it.cause }.any { it is OperationCanceledException },
            )
        } finally {
            realDb.close()
        }
    }

    private class SimpleTagCursor(private val delegate: android.database.Cursor) :
        CursorWrapper(delegate), Bucket.ObjectCursor<Tag> {
        override fun getSimperiumKey(): String = delegate.getString(0)

        override fun getObject(): Tag = Tag(getSimperiumKey()).apply { name = delegate.getString(1) }
    }

    private class DatabaseOverrideTagCursor(
        private val delegate: android.database.Cursor,
        overrideDb: SQLiteDatabase,
    ) : CursorWrapper(
        org.mockito.kotlin.mock<SQLiteCursor>().apply {
            whenever(database).thenReturn(overrideDb)
        },
    ), Bucket.ObjectCursor<Tag> {
        override fun moveToNext(): Boolean = delegate.moveToNext()
        override fun getColumnIndex(columnName: String?): Int = delegate.getColumnIndex(columnName)
        override fun getString(columnIndex: Int): String? = delegate.getString(columnIndex)
        override fun getSimperiumKey(): String = delegate.getString(0)
        override fun getObject(): Tag = Tag(getSimperiumKey()).apply { name = delegate.getString(1) }
        override fun close() = delegate.close()
    }

    private fun walkCount(name: String): Int = notesBucket.query().execute().use { notes ->
        var count = 0
        while (notes.moveToNext()) {
            if (name in notes.getObject().tags) count++
        }
        count
    }

    private fun countingTagsBucket(): Bucket<Tag> {
        val counting = spy(tagsBucket)
        doAnswer { CountingTagsCursor(tagsBucket.searchObjects(it.getArgument<Query<Tag>>(0))) }
            .whenever(counting).searchObjects(any())
        return counting
    }

    private inner class CountingTagsCursor(private val rows: Bucket.ObjectCursor<Tag>) :
        CursorWrapper(rows), Bucket.ObjectCursor<Tag> {
        override fun getSimperiumKey(): String = rows.simperiumKey

        override fun getObject(): Tag {
            tagsRead++
            return rows.getObject()
        }
    }

    private fun countingNotesBucket(): Bucket<Note> {
        val counting = spy(notesBucket)
        doAnswer { CountingCursor(notesBucket.searchObjects(it.getArgument<Query<Note>>(0))) }
            .whenever(counting).searchObjects(any())
        return counting
    }

    private inner class CountingCursor(private val rows: Bucket.ObjectCursor<Note>) :
        CursorWrapper(rows), Bucket.ObjectCursor<Note> {
        override fun getSimperiumKey(): String = rows.simperiumKey

        override fun getObject(): Note {
            notesRead++
            return rows.getObject()
        }
    }

    private fun saveTag(key: String, name: String) {
        application.mBuckets.tags.newObject(key).apply { this.name = name }.save()
        val expected = ++tagsSaved
        waitUntil("the tag $name") { application.mBuckets.tags.query().count() == expected }
    }

    private var tagsSaved = 0

    private fun saveNote(key: String, tags: List<String>, isDeleted: Boolean = false) {
        val note = notesBucket.newObject(key)
        note.content = key
        note.tags = tags
        note.isDeleted = isDeleted
        note.save()
    }

    // A note's index is written after the note, so wait for it.
    private fun waitForIndexedNotes(count: Int) = waitUntil("the notes' tags in the index") {
        application.openOrCreateDatabase("simperium-store", 0, null).use { database ->
            database.rawQuery("SELECT count(DISTINCT key) FROM indexes WHERE bucket = 'note' AND name = 'tags'", null)
                .use {
                    it.moveToFirst()
                    it.getInt(0) == count
                }
        }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            assertTrue("Never saw $what", System.nanoTime() < deadline)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    companion object {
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
