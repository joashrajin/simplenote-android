package com.automattic.simplenote.models

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOutOfMemoryException
import androidx.test.core.app.ApplicationProvider
import com.simperium.android.IncrementalPersistentStore
import com.simperium.android.PersistentStore
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Query
import com.simperium.client.User
import com.simperium.storage.StorageProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A start indexes the notes whose index may not match their row, and all of them when that can't be known. A note
 * that was skipped still has the title that a test wrote over its index.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IncrementalReindexTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val database: SQLiteDatabase = context.openOrCreateDatabase("incremental-reindex", 0, null)
    private val ghosts = mock<GhostStorageProvider> {
        on { getGhost(any(), any()) } doAnswer { Ghost(it.getArgument<String>(1)) }
    }
    private var fingerprint = "installed once"
    private var now = 1_000_000_000L
    private var unreadable: String? = null
    private lateinit var schema: Note.Schema
    private lateinit var store: StorageProvider.BucketStore<Note>
    private lateinit var bucket: Bucket<Note>

    @Before
    fun addNotes() {
        start()
        KEYS.forEach { save(it, "Title of $it\nbody of $it") }
        start()
    }

    @Test
    fun aStartAfterAFullOneIndexesNothing() {
        tamper()

        start()

        assertEquals(KEYS.map { TAMPERED }, titles())
    }

    @Test
    fun aRowWrittenWithoutItsIndexIsIndexed() {
        tamper()
        // As a process leaves it that died between the two commits of a save.
        database.execSQL(
            "UPDATE objects SET data = ? WHERE key = 'b'",
            arrayOf("${properties("Newer text")}"),
        )

        start()

        assertEquals(listOf(TAMPERED, "Newer text", TAMPERED), titles())
        assertEquals(listOf("b"), found("Newer"))
        assertEquals(0, count(IncrementalPersistentStore.STALE_TABLE))
    }

    @Test
    fun aRowWithoutAnIndexIsIndexed() {
        database.execSQL("DELETE FROM indexes WHERE key = 'c'")
        database.execSQL("DELETE FROM note_ft WHERE key = 'c'")
        tamper()

        start()

        assertEquals(listOf(TAMPERED, TAMPERED, "Title of c"), titles())
        assertEquals(listOf("c"), found("body c"))
    }

    @Test
    fun aRowAddedByAnotherStoreIsIndexed() {
        database.execSQL(
            "INSERT INTO objects (bucket, key, data) VALUES ('note', 'd', ?)",
            arrayOf("${properties("Added")}"),
        )

        start()

        assertEquals(listOf("Title of a", "Title of b", "Title of c", "Added"), titles(KEYS + "d"))
    }

    @Test
    fun anotherInstallOrSystemIndexesEveryNote() {
        tamper()
        fingerprint = "installed again"

        start()

        assertEquals(KEYS.map { "Title of $it" }, titles())
    }

    @Test
    fun afterAWeekOrAClockSetBackEveryNoteIsIndexed() {
        tamper()
        now += TimeUnit.DAYS.toMillis(7) + 1
        start()
        assertEquals(KEYS.map { "Title of $it" }, titles())

        tamper()
        now -= TimeUnit.DAYS.toMillis(1)
        start()
        assertEquals(KEYS.map { "Title of $it" }, titles())
    }

    @Test
    fun aMissingTextIndexIsFilledAgain() {
        database.execSQL("DROP TABLE note_ft")

        start()

        assertEquals(KEYS.toList(), found("body").sorted())
    }

    @Test
    fun rowsFromBeforeTheWritesWereWatchedAreAllIndexed() {
        tamper()
        // As an index that 2.40 left: none of the new tables or triggers.
        database.rawQuery("SELECT name FROM sqlite_master WHERE type = 'trigger'", null).use {
            while (it.moveToNext()) database.execSQL("DROP TRIGGER ${it.getString(0)}")
        }
        database.execSQL("DROP TABLE ${IncrementalPersistentStore.STATE_TABLE}")

        start()

        assertEquals(KEYS.map { "Title of $it" }, titles())
    }

    @Test
    fun aFullRunThatDidNotFinishIsRunAgain() {
        fingerprint = "updated"
        // The reindexer fails at its first note, and leaves its queue. It reports the index all the same.
        database.execSQL("CREATE TRIGGER no_room BEFORE INSERT ON indexes BEGIN SELECT RAISE(FAIL, 'full'); END")
        start()
        database.execSQL("DROP TRIGGER no_room")
        tamper()

        start()

        assertEquals(KEYS.map { "Title of $it" }, titles())
    }

    @Test
    fun aNoteSavedDuringARunIsIndexedAgainAtTheNextStart() {
        fingerprint = "updated"
        start(awaitRun = false)
        save("b", "Saved during the run")
        awaitReindexer()
        tamper()

        start()

        assertEquals(listOf(TAMPERED, "Saved during the run", TAMPERED), titles())
        assertEquals(0, count(IncrementalPersistentStore.RECHECK_TABLE))
    }

    @Test
    fun aNoteWrittenByTwoThreadsAtOnceIsIndexedAtTheNextStart() {
        val isInside = CountDownLatch(1)
        val mayGoOn = CountDownLatch(1)
        val first = note("b", "First writer")
        val rows = object : ArrayList<com.simperium.client.BucketSchema.Index>(schema.indexesFor(first)) {
            override fun iterator(): MutableIterator<com.simperium.client.BucketSchema.Index> {
                // The first writer has stored its row, and now writes its index.
                isInside.countDown()
                mayGoOn.await(10, TimeUnit.SECONDS)
                return super.iterator()
            }
        }
        val writer = thread { store.save(first, "b", "${first.diffableValue}", rows) }
        isInside.await(10, TimeUnit.SECONDS)
        val second = thread { save("b", "Second writer") }
        waitUntilCounted(IncrementalPersistentStore.RECHECK_TABLE, mayGoOn)
        writer.join()
        second.join()
        tamper()

        start()

        assertEquals(listOf(TAMPERED, "Second writer", TAMPERED), titles())
    }

    @Test
    fun aNoteThatCouldNotBeReadIsTriedAgainAtTheNextStart() {
        fingerprint = "updated"
        start(awaitRun = false)
        save("b", "Saved during the run")
        awaitReindexer()
        tamper()
        unreadable = "b"
        start()

        unreadable = null
        start()

        assertEquals(listOf(TAMPERED, "Saved during the run", TAMPERED), titles())
    }

    @Test
    fun aNoteThatCannotBeReadDoesNotMakeEveryStartIndexEveryNote() {
        tamper()
        fingerprint = "updated"
        unreadable = "b"
        start()
        assertEquals(listOf("Title of a", TAMPERED, "Title of c"), titles())
        tamper()

        // Still unreadable, and then readable.
        start()
        assertEquals(KEYS.map { TAMPERED }, titles())
        unreadable = null
        start()

        assertEquals(listOf(TAMPERED, "Title of b", TAMPERED), titles())
    }

    @Test
    fun aDeletedNoteLeavesNoMark() {
        database.execSQL("UPDATE objects SET data = data WHERE key = 'a'")
        store.delete(note("a", "Title of a"))

        assertEquals(0, count(IncrementalPersistentStore.STALE_TABLE))
    }

    @Test
    fun aDownloadThatWasCutOffKeepsWhatItStored() {
        store.reset()
        start()
        save("a", "Downloaded")
        // The second note's row is stored, and the process dies before its index.
        database.execSQL(
            "INSERT INTO objects (bucket, key, data) VALUES ('note', 'b', ?)",
            arrayOf("${properties("Cut off")}"),
        )

        start()

        assertEquals(listOf("Downloaded", "Cut off"), titles(listOf("a", "b")))
    }

    @Test
    fun otherBucketsAreStoredAsBefore() {
        val tags = IncrementalPersistentStore(database, { fingerprint }).createStore("tag", Note.Schema())

        assertEquals(
            PersistentStore(database).createStore("tag", Note.Schema()).javaClass.simpleName,
            tags.javaClass.simpleName,
        )
    }

    /** A new process: new store and bucket over the same file. */
    private fun start(awaitRun: Boolean = true) {
        stopReindexer()
        schema = spy(Note.Schema())
        // As Bucket.get meets it, which calls the note missing, so that the reindexer passes over it.
        doAnswer {
            val isReindexer = Thread.currentThread().name == "note-reindexer"
            if (isReindexer && it.arguments[0] == unreadable) throw SQLiteOutOfMemoryException()
            it.callRealMethod()
        }.whenever(schema).buildWithDefaults(any(), any())
        store = IncrementalPersistentStore(database, { fingerprint }, { now }).createStore(Note.BUCKET_NAME, schema)
        bucket = Bucket(Executor { it.run() }, Note.BUCKET_NAME, schema, User(), store, ghosts)
        store.prepare(bucket)
        if (awaitRun) awaitReindexer()
    }

    private fun reindexers() = Thread.getAllStackTraces().keys.filter { it.name == "note-reindexer" }

    private fun awaitReindexer() = reindexers().forEach { it.join(10_000) }

    // Its queue goes with it, as with the next start's prepare.
    private fun stopReindexer() = reindexers().forEach {
        it.interrupt()
        it.join(10_000)
    }

    private fun waitUntilCounted(table: String, then: CountDownLatch) {
        val deadline = System.currentTimeMillis() + 10_000
        while (count(table) == 0 && System.currentTimeMillis() < deadline) Thread.sleep(5)
        then.countDown()
    }

    private fun properties(text: String) = JSONObject()
        .put(Note.CONTENT_PROPERTY, text)
        .put(Note.MODIFICATION_DATE_PROPERTY, 1_700_000_000)

    private fun note(key: String, text: String) =
        schema.buildWithDefaults(key, properties(text)).also { it.bucket = bucket }

    private fun save(key: String, text: String) {
        val note = note(key, text)
        store.save(note, key, "${note.diffableValue}", schema.indexesFor(note))
    }

    private fun tamper() =
        database.execSQL("UPDATE indexes SET value = '$TAMPERED' WHERE name = '${Note.TITLE_INDEX_NAME}'")

    private fun titles(keys: List<String> = KEYS) = keys.map { key ->
        database.rawQuery(
            "SELECT value FROM indexes WHERE key = ? AND name = ?",
            arrayOf(key, Note.TITLE_INDEX_NAME),
        ).use {
            it.moveToFirst()
            it.getString(0)
        }
    }

    private fun found(words: String): List<String> =
        bucket.query().where(Query.FullTextMatch(words)).execute().use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.simperiumKey) }
        }

    private fun count(table: String) = database.rawQuery("SELECT count(*) FROM $table", null).use {
        it.moveToFirst()
        it.getInt(0)
    }

    private companion object {
        val KEYS = listOf("a", "b", "c")
        const val TAMPERED = "tampered"
    }
}
