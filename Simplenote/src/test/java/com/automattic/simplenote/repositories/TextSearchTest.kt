package com.automattic.simplenote.repositories

import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.CancellationSignal
import android.os.Looper
import android.os.OperationCanceledException
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.hasUnstoredChanges
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.search.SortOrder
import com.simperium.android.SearchStatements
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.util.ReflectionHelpers
import java.util.Calendar
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/** A search read in parts against the same search read whole, on the app's own database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextSearchTest {
    private lateinit var bucket: Bucket<Note>
    private lateinit var database: SQLiteDatabase
    private lateinit var repository: SimperiumNotesRepository
    private val statements = mutableListOf<String>()
    private val cursors = mutableListOf<Cursor>()

    @Before
    fun storeNotes() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        bucket = application.mBuckets.notes
        database = application.openOrCreateDatabase("simperium-store", 0) { _, driver, editTable, query ->
            statements.add(query.toString().substringAfter(": "))
            SQLiteCursor(driver, editTable, query).also(cursors::add)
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
        waitUntilIndexed(NOTES + 1)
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
    fun aNoteWithoutASyncedCopyIsStillReadFromItsStoredData() = runBlocking {
        save("unsynced", "A needle without a synced copy") { it.isMarkdownEnabled = true }
        forgetSyncedCopy("unsynced")
        val search = repository.openTextSearch(request("needle"))!!

        search.rows(listOf("unsynced")).use { rows ->
            assertTrue(rows.moveToNext())
            assertEquals(true, rows.getObject()?.isMarkdownEnabled)
        }
    }

    @Test
    fun aNoteTooLongToReadIsNotReadFromItsStoredData() = runBlocking {
        val note = bucket.newObject("long")
        note.content = "A needle before " + "a very long tail ".repeat(200_000)
        note.save()
        waitUntilIndexed(NOTES + 2)
        forgetSyncedCopy("long")
        val search = repository.openTextSearch(request("needle"))!!

        search.rows(listOf("long")).use { rows ->
            assertTrue(rows.moveToNext())
            assertNull(rows.getObject())
        }
    }

    @Test
    fun aSyncedCopyTooLongToReadDoesNotEndTheSearch() = runBlocking {
        val copy = JSONObject().put(Note.CONTENT_PROPERTY, "a very long tail ".repeat(200_000))
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore")
            .saveGhost(bucket, Ghost(key(1), 1, copy))
        val search = repository.openTextSearch(request("needle"))!!

        search.rows(listOf(key(1))).use { rows ->
            assertTrue(rows.moveToNext())
            assertNull(rows.getObject())
        }
    }

    @Test
    fun aNoteWithMoreMatchesThanAWindowHoldsIsFoundInPartsAndWhole() = runBlocking {
        val note = bucket.newObject("long")
        note.content = "A needle\n" + "needle after ".repeat(250_000)
        note.save()
        waitUntil("the long note is indexed") {
            runBlocking { "long" in repository.openTextSearch(request("needle"))!!.keys }
        }

        val part = repository.openTextSearch(request("needle"))!!.rows(listOf("long"))
        val whole = (repository.search(request("needle")) as NoteQueryResult.Notes).cursor

        assertEquals(listOf("long"), rows(part).map { it.first() })
        assertTrue("long" in rows(whole).map { it.first() })
    }

    @Test
    fun aCancelledSearchStopsItsStatement() = runBlocking {
        val prepared = SearchStatements(database, Note.BUCKET_NAME, Note.Schema())
        val started = CountDownLatch(1)
        val cancellable = repositoryOver { prepared.also { started.countDown() } }
        // While this is open, a statement from another thread waits for the connection.
        database.beginTransaction()
        try {
            val read = launch(Dispatchers.Default) { cancellable.openTextSearch(request("needle")) }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            read.cancel()
            withTimeout(10_000) { read.join() }
        } finally {
            database.endTransaction()
        }
    }

    @Test
    fun aSearchCancelledAsItsRowsArriveClosesThem() {
        val caller = QueuedDispatcher()
        val io = QueuedDispatcher()
        val queued = repositoryOver(io) { SearchStatements(database, Note.BUCKET_NAME, Note.Schema()) }
        var search: TextSearch? = null
        CoroutineScope(caller).launch { search = queued.openTextSearch(request("needle")) }
        caller.runAll()
        io.runAll()
        caller.runAll()
        cursors.clear()
        var isReceived = false
        val read = CoroutineScope(caller).launch {
            search!!.rows(search!!.keys)
            isReceived = true
        }
        caller.runAll()
        // The rows are read, and on their way to a caller that is cancelled before it gets them.
        io.runAll()
        read.cancel()
        caller.runAll()

        assertFalse(isReceived)
        assertTrue(cursors.isNotEmpty())
        assertTrue(cursors.all { it.isClosed })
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

    @Test
    fun interlinkSuggestionsStripsNoteDataLimitsRowsAndPreservesPinnedFirstOrder() = runBlocking {
        val result = repository.interlinkSuggestions("Title", SortOrder.MODIFIED_DESC) as NoteQueryResult.Notes

        val suggestions = result.cursor.use { cursor ->
            assertEquals(SimperiumNotesRepository.INTERLINK_SUGGESTIONS_LIMIT, cursor.count)
            val titleColumn = cursor.getColumnIndexOrThrow(Note.TITLE_INDEX_NAME)
            val keyColumn = cursor.getColumnIndexOrThrow(Note.KEY_PROPERTY)
            buildList {
                while (cursor.moveToNext()) {
                    add(cursor.getString(keyColumn).replace("note", "") to cursor.getString(titleColumn))
                }
            }
        }

        val interlinkSql = statements.last { "LIKE" in it }
        assertFalse("Expected objects.data to be stripped: $interlinkSql", "object_data" in interlinkSql)
        assertFalse("Expected objects.data to be stripped: $interlinkSql", "objects.data" in interlinkSql)
        assertTrue(
            "Expected LIMIT ${SimperiumNotesRepository.INTERLINK_SUGGESTIONS_LIMIT}: $interlinkSql",
            "LIMIT ${SimperiumNotesRepository.INTERLINK_SUGGESTIONS_LIMIT}" in interlinkSql
        )

        val expectedQuery = bucket.query()
        expectedQuery.include(Note.PINNED_INDEX_NAME)
        expectedQuery.include(Note.TITLE_INDEX_NAME)
        expectedQuery.where(Note.DELETED_PROPERTY, com.simperium.client.Query.ComparisonType.NOT_EQUAL_TO, true)
        expectedQuery.where(Note.TITLE_INDEX_NAME, com.simperium.client.Query.ComparisonType.LIKE, "%Title%")
        expectedQuery.order(Note.PINNED_INDEX_NAME, com.simperium.client.Query.SortType.DESCENDING)
        expectedQuery.order(Note.MODIFIED_INDEX_NAME, com.simperium.client.Query.SortType.DESCENDING)
        val expected = expectedQuery.execute().use { cursor ->
            val titleColumn = cursor.getColumnIndexOrThrow(Note.TITLE_INDEX_NAME)
            val keyColumn = cursor.getColumnIndexOrThrow(Note.KEY_PROPERTY)
            buildList {
                while (cursor.moveToNext() && size < SimperiumNotesRepository.INTERLINK_SUGGESTIONS_LIMIT) {
                    add(cursor.getString(keyColumn).replace("note", "") to cursor.getString(titleColumn))
                }
            }
        }

        assertEquals(expected, suggestions)
    }

    @Test
    fun interlinkSuggestionsExcludesOpenNoteKeyInSql() = runBlocking {
        val openNote = bucket.newObject("open-note-self")
        openNote.content = "Project Roadmap"
        openNote.save()
        val otherNote = bucket.newObject("other-note-target")
        otherNote.content = "Project Kickoff"
        otherNote.save()
        waitUntilIndexed(NOTES + 3)

        val result = repository.interlinkSuggestions(
            "Project",
            SortOrder.MODIFIED_DESC,
            excludeNoteKey = "open-note-self",
        ) as NoteQueryResult.Notes

        val keys = result.cursor.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(cursor.simperiumKey)
                }
            }
        }

        assertEquals(listOf("other-note-target"), keys)
    }

    @Test
    fun interlinkSuggestionsReadsTitleAndKeyOnLongNotesWithoutCursorWindowFailure() = runBlocking {
        val note = bucket.newObject("long-interlink")
        note.content = "Long interlink target\n" + "a very long tail ".repeat(200_000)
        note.save()
        waitUntilIndexed(NOTES + 2)

        val result = repository.interlinkSuggestions("Long interlink target", SortOrder.MODIFIED_DESC)
            as NoteQueryResult.Notes

        result.cursor.use { cursor ->
            assertEquals(1, cursor.count)
            assertTrue(cursor.moveToFirst())
            assertEquals(
                "Long interlink target",
                cursor.getString(cursor.getColumnIndexOrThrow(Note.TITLE_INDEX_NAME))
            )
            assertEquals(
                "long-interlink",
                cursor.getString(cursor.getColumnIndexOrThrow(Note.KEY_PROPERTY)).replace("note", "")
            )
        }
    }

    @Test
    fun interlinkSuggestionsCancelledAsRowsArriveClosesCursor() {
        val caller = QueuedDispatcher()
        val io = QueuedDispatcher()
        val queued = repositoryOver(io) { SearchStatements(database, Note.BUCKET_NAME, Note.Schema()) }
        cursors.clear()
        var isReceived = false
        val read = CoroutineScope(caller).launch {
            queued.interlinkSuggestions("Title", SortOrder.MODIFIED_DESC)
            isReceived = true
        }
        caller.runAll()
        io.runAll()
        read.cancel()
        caller.runAll()

        assertFalse(isReceived)
        assertTrue(cursors.isNotEmpty())
        assertTrue(cursors.all { it.isClosed })
    }

    private fun forgetSyncedCopy(key: String) =
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore").deleteGhost(bucket, key)

    private fun repositoryOver(searchDatabase: NoteSearchDatabase) = repositoryOver(Dispatchers.IO, searchDatabase)

    private fun repositoryOver(dispatcher: CoroutineDispatcher, searchDatabase: NoteSearchDatabase) =
        SimperiumNotesRepository(bucket, SearchQueryBuilder(), dispatcher, searchDatabase)

    private class QueuedDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue.addLast(block)
        }

        fun runAll() {
            while (queue.isNotEmpty()) {
                queue.removeFirst().run()
            }
        }
    }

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

    // Simperium stores a note's row first and its indexes after, so the row alone doesn't make a note findable.
    private fun waitUntilIndexed(notes: Int) =
        waitUntil("$notes notes with their indexes") { !bucket.hasUnstoredChanges() && bucket.count() == notes }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        // Storing and indexing a note of 3 million characters can take a busy CI machine more than 10 s
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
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
