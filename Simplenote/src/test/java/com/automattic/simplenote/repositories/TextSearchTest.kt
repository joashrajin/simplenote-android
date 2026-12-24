package com.automattic.simplenote.repositories

import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.CancellationSignal
import android.os.Looper
import android.os.OperationCanceledException
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SortOrder
import com.simperium.android.SearchStatements
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Calendar
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A search read in parts against the same search read whole, on the app's own database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextSearchTest {
    private lateinit var bucket: Bucket<Note>
    private lateinit var database: SQLiteDatabase
    private lateinit var repository: SimperiumNotesRepository
    private val statements = mutableListOf<String>()

    @Before
    fun storeNotes() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        bucket = application.mBuckets.notes
        database = application.openOrCreateDatabase("simperium-store", 0) { _, driver, editTable, query ->
            statements.add(query.toString().substringAfter(": "))
            SQLiteCursor(driver, editTable, query)
        }
        repository = repositoryOver { SearchStatements(database, Note.BUCKET_NAME, Note.Schema()) }
        for (index in 0 until NOTES) {
            val tags = listOfNotNull("work".takeIf { index % 2 == 0 }, "workshop".takeIf { index % 3 == 0 })
            save(key(index), "Title ${NOTES - index}\nA needle in note $index") { note ->
                note.tags = tags
                note.isPinned = index % 11 == 0
                note.isDeleted = index % 13 == 0
                note.creationDate = minutesAgo(NOTES - index)
                note.modificationDate = minutesAgo(index + 1)
            }
        }
        save("other", "No match here")
        waitUntil("the notes are stored") { bucket.count() == NOTES + 1 }
        statements.clear()
    }

    @After
    fun close() = database.close()

    @Test
    fun bothWaysReadTheSameRowsInTheSameOrder() = runBlocking {
        val requests = listOf(
            request("needle"),
            request("need", sort = SortOrder.CREATED_ASC),
            request("needle", sort = SortOrder.CONTENT_DESC),
            request("needle", filter = NoteFilter.InTag("work")),
            request("needle", filter = NoteFilter.Trash),
            request("needle", filter = NoteFilter.Untagged),
            // The prefix matches two tags of one note, which joins it twice.
            request("needle tag:wor", isLastTagPrefix = true),
            request("needle tag:workshop"),
            request("title 1", pinnedFirst = true),
        )

        for (request in requests) {
            val whole = rows((repository.search(request) as NoteQueryResult.Notes).cursor)
            val search = repository.openTextSearch(request)!!
            val parts = search.keys.chunked(40).flatMap { keys ->
                val rows = rows(search.rows(keys))
                keys.map { key -> rows.first { it.first() == key } }
            }

            assertTrue("$request found nothing", whole.isNotEmpty())
            assertEquals("$request", whole, parts)
        }
    }

    // Reading the objects first would run the whole match once for each of them, which takes minutes with thousands.
    @Test
    fun everyStatementReadsTheTextTableFirst() = runBlocking {
        val search = repository.openTextSearch(request("needle tag:work", filter = NoteFilter.InTag("work")))!!
        save(key(2), "Title again\nA needle that moved")
        search.rows(search.keys).close()

        // The order, the rows by their docids, and the one whose docid changed by its key.
        val searches = statements.filter { "MATCH" in it }
        assertEquals(3, searches.size)
        for (statement in searches) {
            val plan = database.rawQuery("EXPLAIN QUERY PLAN $statement", null).use { cursor ->
                val detail = cursor.getColumnIndexOrThrow("detail")
                buildList {
                    while (cursor.moveToNext()) {
                        add(cursor.getString(detail))
                    }
                }
            }
            val first = plan.first { it.startsWith("SCAN") || it.startsWith("SEARCH") }
            assertTrue("$plan for $statement", first.contains("note_ft"))
        }
    }

    @Test
    fun aSearchWithoutWordsIsReadWhole() = runBlocking {
        assertNull(repository.openTextSearch(request("")))
        assertNull(repository.openTextSearch(request("tag:work")))
        assertNull(repository.openTextSearch(request("tag:work ")))
    }

    @Test
    fun aSearchTheDatabaseRefusesIsLeftToSearch() = runBlocking {
        val refused = repositoryOver { throw SQLiteException("no such table") }

        assertNull(refused.openTextSearch(request("needle")))
    }

    @Test
    fun aNoteSavedOrRemovedAfterTheOrderWasReadIsNeitherLostNorWrong() = runBlocking {
        val search = repository.openTextSearch(request("needle"))!!
        // A save gives a note's text a new docid. The last one's is given out again to the next note.
        save(key(1), "Title again\nThe needle moved in note 1")
        save(key(2), "Title again\nNothing to find")
        bucket.get(key(NOTES - 1)).delete()
        waitUntil("the changes are stored") { isGone(key(NOTES - 1)) }
        save("new", "A needle that was not there")
        waitUntil("the new note is stored") { !isGone("new") }

        val asked = search.keys
        val found = asked.chunked(40).flatMap { rows(search.rows(it)) }.associateBy { it.first() }

        val expected = asked - key(2) - key(NOTES - 1)
        assertEquals(expected, asked.filter { it in found })
        assertTrue(found.getValue(key(1))[MATCHED_CONTENT]!!.contains("moved"))
    }

    @Test(expected = CancellationException::class)
    fun aCancelledStatementIsACancellation() {
        val cancelled = repositoryOver { throw OperationCanceledException() }
        runBlocking { cancelled.openTextSearch(request("needle")) }
    }

    @Test
    fun cancellingTheReadOfAListStopsItsStatement() = runBlocking {
        val asked = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val statements = mock<SearchStatements<Note>> {
            on { allRows(any(), any()) } doAnswer { invocation ->
                val signal = invocation.getArgument<CancellationSignal>(1)
                asked.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (!signal.isCanceled && System.nanoTime() < deadline) Thread.sleep(10)
                if (signal.isCanceled) stopped.countDown()
                throw OperationCanceledException()
            }
        }
        val reading = launch(Dispatchers.Default) { repositoryOver { statements }.search(request("")) }
        assertTrue(asked.await(10, TimeUnit.SECONDS))

        reading.cancel()
        reading.join()

        assertTrue(stopped.await(0, TimeUnit.SECONDS))
    }

    private fun repositoryOver(searchDatabase: NoteSearchDatabase) =
        SimperiumNotesRepository(bucket, SearchQueryBuilder(), Dispatchers.IO, searchDatabase)

    private fun request(
        text: String,
        filter: NoteFilter = NoteFilter.AllNotes,
        sort: SortOrder = SortOrder.MODIFIED_DESC,
        pinnedFirst: Boolean = false,
        isLastTagPrefix: Boolean = false,
    ) = NoteSearchRequest(filter, text, sort, pinnedFirst, isLastTagPrefix)

    // The key, title and highlights of each row.
    private fun rows(cursor: Bucket.ObjectCursor<Note>): List<List<String?>> = cursor.use {
        val columns = listOf("title", "match_offsets", "matchedTitle", "matchedContent", "modified", "pinned")
            .map(cursor::getColumnIndexOrThrow)
        buildList {
            while (cursor.moveToNext()) {
                add(listOf(cursor.simperiumKey) + columns.map(cursor::getString))
            }
        }
    }

    private fun key(index: Int) = "note%03d".format(index)

    private fun minutesAgo(minutes: Int) = Calendar.getInstance().apply {
        timeInMillis = NOW - TimeUnit.MINUTES.toMillis(minutes.toLong())
    }

    private fun save(key: String, content: String, change: (Note) -> Unit = {}) {
        val note = try {
            bucket.get(key)
        } catch (_: BucketObjectMissingException) {
            bucket.newObject(key)
        }
        note.content = content
        change(note)
        note.save()
        waitUntil("$key is stored") { !isGone(key) && bucket.get(key).content == content }
    }

    private fun isGone(key: String) = try {
        bucket.get(key)
        false
    } catch (_: BucketObjectMissingException) {
        true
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
        private const val NOTES = 90
        private const val MATCHED_CONTENT = 4
        private const val NOW = 1_700_000_000_000L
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
