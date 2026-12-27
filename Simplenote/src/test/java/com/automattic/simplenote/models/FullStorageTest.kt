package com.automattic.simplenote.models

import android.app.Application
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.Importer
import com.automattic.simplenote.TOO_MUCH_TEXT
import com.automattic.simplenote.fill
import com.automattic.simplenote.makeRoom
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.simperium.client.BucketSchema
import com.simperium.client.RemoteChange
import com.simperium.storage.StorageProvider.BucketStore
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.concurrent.thread

/** Saves that find no room in Simperium's own SQLite store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FullStorageTest {
    private val database = SQLiteDatabase.create(null)
    private val backgroundWrites = BackgroundWrites()
    private val fixture = NotesBucketFixture(database, backgroundWrites)
    private val bucket = fixture.bucket
    private val pool = fixture.pool
    private val reported = ArrayList<String>()

    init {
        bucket.addOnSaveObjectListener { _, note -> reported.add(note.content) }
    }

    @Test
    fun aSaveWithNoRoomIsKeptAndNeitherStoredSentNorReported() {
        addNote("synced")
        database.fill()

        save(TOO_MUCH_TEXT)
        pool.runAll()

        assertEquals("synced", storedContent())
        assertEquals(TOO_MUCH_TEXT, bucket.getNewest(KEY).content)
        assertEquals(TOO_MUCH_TEXT, bucket.getUnstored(KEY)?.content)
        assertTrue(bucket.hasUnstoredChanges())
        assertEquals(setOf(KEY), bucket.unsavedKeys.value)
        assertEquals(emptyList<String>(), reported)
        verify(fixture.channel, never()).queueLocalChange(any())
    }

    @Test
    fun onlyOneFailedSaveIsTriedAtATimeUntilOneIsStored() {
        val tried = ArrayList<String>()
        var isFull = true
        val notes = NotesBucketFixture(
            storeFault = { store ->
                object : BucketStore<Note> by store {
                    override fun save(note: Note, key: String?, json: String?, indexes: List<BucketSchema.Index>?) {
                        tried.add(note.simperiumKey)
                        if (isFull) throw SQLiteFullException("database or disk is full")
                        store.save(note, key, json, indexes)
                    }
                }
            },
        )
        listOf("a", "b", "c").forEach { key -> notes.bucket.newObject(key).apply { content = key }.save() }
        notes.pool.runAll()
        tried.clear()

        notes.bucket.retryFailedSaves()
        notes.pool.runAll()
        assertEquals(1, tried.size)

        isFull = false
        tried.clear()
        notes.bucket.retryFailedSaves()
        notes.pool.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        notes.pool.runAll()

        assertEquals(listOf("a", "b", "c"), tried.sorted())
        assertEquals(emptySet<String>(), notes.bucket.unsavedKeys.value)
    }

    @Test
    fun whatWaitedForASaveThatALogoutDiscardsStillRuns() {
        var isRun = false
        addNote("synced")
        save("typed")
        bucket.whenAllStored { isRun = true }

        backgroundWrites.discardDuring {}
        pool.runAll()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(isRun)
    }

    @Test
    fun deletingTheSaveBeingTriedStillLeavesATimerForTheOthers() {
        var isFull = true
        var whileTried: (Note) -> Unit = {}
        val notes = NotesBucketFixture(
            storeFault = { store ->
                object : BucketStore<Note> by store {
                    override fun save(note: Note, key: String?, json: String?, indexes: List<BucketSchema.Index>?) {
                        whileTried(note)
                        if (isFull) throw SQLiteFullException("database or disk is full")
                        store.save(note, key, json, indexes)
                    }
                }
            },
        )
        listOf("a", "b").forEach { key -> notes.bucket.newObject(key).apply { content = key }.save() }
        notes.pool.runAll()

        // The timer tries one of the two, which is deleted while it is being stored.
        isFull = false
        whileTried = { note ->
            whileTried = {}
            note.delete()
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        notes.pool.runAll()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
        notes.pool.runAll()

        assertEquals(emptySet<String>(), notes.bucket.unsavedKeys.value)
    }

    @Test
    fun anImportThatCannotBeStoredIsNotReportedAsDone() {
        pool.holds = false
        val repository = SimperiumNotesRepository(bucket, mock(), Dispatchers.Unconfined)
        database.fill()

        val failure = assertThrows(Importer.ImportException::class.java) {
            Importer(repository, mock()).dispatchFileImport("txt", TOO_MUCH_TEXT)
        }

        assertEquals(Importer.FailureReason.FileError, failure.reason)
    }

    @Test
    fun onceThereIsRoomTheKeptTextIsStoredSentAndReportedOnce() {
        addNote("synced")
        database.fill()
        save(TOO_MUCH_TEXT)
        pool.runAll()

        database.makeRoom()
        bucket.retryFailedSaves()
        pool.runAll()
        bucket.retryFailedSaves()
        pool.runAll()

        assertEquals(TOO_MUCH_TEXT, storedContent())
        assertEquals(listOf(TOO_MUCH_TEXT), reported)
        assertNull(bucket.getUnstored(KEY))
        assertFalse(bucket.hasUnstoredChanges())
        assertEquals(emptySet<String>(), bucket.unsavedKeys.value)
        verify(fixture.channel, times(1)).queueLocalChange(KEY)
    }

    @Test
    fun aNewerTextReplacesTheOneThatFailedAndIsTriedAtOnce() {
        addNote("synced")
        database.fill()
        save(TOO_MUCH_TEXT)
        pool.runAll()

        save("$TOO_MUCH_TEXT and more")
        pool.runAll()
        assertEquals("$TOO_MUCH_TEXT and more", bucket.getNewest(KEY).content)

        database.makeRoom()
        save("the newest")
        pool.runAll()

        assertEquals("the newest", storedContent())
        assertEquals(listOf("the newest"), reported)
        assertEquals(emptySet<String>(), bucket.unsavedKeys.value)
    }

    @Test
    fun aSaveMadeWhileTheFailingOneIsOnItsWayIsTheOneKept() {
        addNote("synced")
        database.fill()
        save(TOO_MUCH_TEXT)
        save("$TOO_MUCH_TEXT and more")

        pool.runAll()

        assertEquals("$TOO_MUCH_TEXT and more", bucket.getNewest(KEY).content)
        database.makeRoom()
        bucket.retryFailedSaves()
        pool.runAll()
        assertEquals("$TOO_MUCH_TEXT and more", storedContent())
    }

    @Test
    fun aNewNoteWithNoRoomIsKeptAndNotReported() {
        addNote("synced", OTHER_KEY)
        database.fill()

        create(TOO_MUCH_TEXT)
        pool.runAll()

        assertNull(storedContent())
        assertEquals(TOO_MUCH_TEXT, bucket.getNewest(KEY).content)
        assertEquals(emptyList<String>(), reported)
        verify(fixture.channel, never()).queueLocalChange(any())

        database.makeRoom()
        bucket.retryFailedSaves()
        pool.runAll()
        assertEquals(TOO_MUCH_TEXT, storedContent())
        assertEquals(listOf(TOO_MUCH_TEXT), reported)
    }

    @Test
    fun aNewNoteWhoseRowAloneIsNotWrittenIsNotReportedAsSaved() {
        addNote("synced", OTHER_KEY)
        // Simperium only logs this, and writes the indexes.
        database.execSQL("CREATE TRIGGER full BEFORE INSERT ON objects BEGIN SELECT RAISE(ABORT, 'full'); END")

        create("new")
        pool.runAll()

        assertEquals(emptyList<String>(), reported)
        assertEquals("new", bucket.getUnstored(KEY)?.content)
        verify(fixture.channel, never()).queueLocalChange(any())

        database.execSQL("DROP TRIGGER full")
        bucket.retryFailedSaves()
        pool.runAll()
        assertEquals("new", storedContent())
        assertEquals(listOf("new"), reported)
    }

    @Test
    fun aFailingDiskIsTreatedAsAFullOne() = assertKept(SQLiteDiskIOException("disk I/O error"))

    @Test
    fun aFullDiskReportedByTheRowItselfIsKept() = assertKept(SQLiteFullException("database or disk is full"))

    @Test
    fun anyOtherFailureIsNotHidden() {
        val memory = NotesBucketFixture()
        memory.addSyncedNote(KEY, "synced")
        memory.store.beforeSave = { throw IllegalStateException("broken") }
        memory.bucket.get(KEY).apply { content = "typed" }.save()

        assertThrows(IllegalStateException::class.java) { memory.pool.runAll() }
    }

    @Test
    fun aTimerTriesAgainAfterAGrowingWait() {
        val memory = NotesBucketFixture()
        memory.addSyncedNote(KEY, "synced")
        var attempts = 0
        memory.store.beforeSave = {
            attempts++
            throw SQLiteFullException("full")
        }
        memory.bucket.get(KEY).apply { content = "typed" }.save()
        memory.pool.runAll()

        fun waitFor(seconds: Long): Int {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
            memory.pool.runAll()
            return attempts
        }

        assertEquals(1, waitFor(4))
        assertEquals(2, waitFor(1))
        assertEquals(2, waitFor(9))
        assertEquals(3, waitFor(1))
        assertEquals(3, waitFor(14))
        assertEquals(4, waitFor(1))

        // However long there was no room, the note is stored soon after there is.
        repeat(40) { waitFor(15) }
        memory.store.beforeSave = {}
        waitFor(15)
        assertEquals("typed", memory.storedContent(KEY))

        // The next failure starts from the short wait again.
        memory.store.beforeSave = { throw SQLiteFullException("full") }
        memory.bucket.get(KEY).apply { content = "more" }.save()
        memory.pool.runAll()
        memory.store.beforeSave = {}
        waitFor(5)
        assertEquals("more", memory.storedContent(KEY))
    }

    @Test
    fun aLogoutDropsTheFailedSaveAndNothingIsTriedAgain() {
        addNote("synced")
        database.fill()
        save(TOO_MUCH_TEXT)
        pool.runAll()

        backgroundWrites.discardDuring { bucket.reset() }
        database.makeRoom()
        bucket.retryFailedSaves()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofHours(1))
        pool.runAll()

        assertNull(storedContent())
        assertNull(bucket.getUnstored(KEY))
        assertFalse(bucket.hasUnstoredChanges())
        assertEquals(emptySet<String>(), bucket.unsavedKeys.value)
        verify(fixture.channel, never()).queueLocalChange(any())
    }

    @Test
    fun aFailedNoteCanStillBeDeleted() {
        addNote("synced")
        database.fill()
        save(TOO_MUCH_TEXT)
        pool.runAll()
        database.makeRoom()

        bucket.getNewest(KEY).delete()
        // Said at once, and done without waiting for a retry.
        assertEquals(emptySet<String>(), bucket.unsavedKeys.value)
        pool.runAll()

        assertNull(storedContent())
        assertNull(bucket.getUnstored(KEY))
    }

    @Test
    fun aDeleteMadeWhileTheFailingSaveIsOnItsWayStillHappens() {
        addNote("synced")
        database.fill()
        save(TOO_MUCH_TEXT)
        bucket.getNewest(KEY).delete()

        pool.runNext()
        assertEquals(emptySet<String>(), bucket.unsavedKeys.value)
        database.makeRoom()
        bucket.retryFailedSaves()
        pool.runAll()

        assertNull(storedContent())
        assertFalse(bucket.hasUnstoredChanges())
    }

    @Test
    fun aDeleteForGoodThatWasAlreadyBeingAppliedKeepsTheFailedTextAsANewNote() {
        addNote("synced")
        database.fill()
        save(TOO_MUCH_TEXT)
        pool.runAll()

        bucket.notifyOnNetworkChangeListeners(com.simperium.client.Bucket.ChangeType.REMOVE, KEY)
        database.makeRoom()
        bucket.retryFailedSaves()
        pool.runAll()

        assertNull(bucket.getUnstored(KEY))
        assertEquals(emptySet<String>(), bucket.unsavedKeys.value)
        assertTrue(TOO_MUCH_TEXT in allContents())
    }

    @Test
    fun aChangeThatWasAlreadyBeingAppliedKeepsTheFailedTextAsANewNote() {
        addNote("one\ntwo\nthree\n")
        database.fill()
        save("one\ntwo\nthree\n$TOO_MUCH_TEXT")
        pool.runAll()

        database.makeRoom()
        bucket.applyRemoteChange(
            remoteChange(JSONObject().put(Note.CONTENT_PROPERTY, JSONObject().put("o", "d").put("v", "-3\t+ONE\t=11")))
        )
        pool.runAll()

        assertEquals("ONE\ntwo\nthree\n", storedContent())
        assertEquals(listOf("ONE\ntwo\nthree\n", "one\ntwo\nthree\n$TOO_MUCH_TEXT").sorted(), allContents().sorted())
        assertEquals(emptySet<String>(), bucket.unsavedKeys.value)
    }

    @Test
    fun aDeleteOfTheIndexThatFailsForRoomLeavesNoTransactionBehind() = assertNoTransactionLeft("indexes")

    @Test
    fun aDeleteOfTheFullTextThatFailsForRoomLeavesNoTransactionBehind() = assertNoTransactionLeft("note_ft_content")

    @Test
    fun aDeleteElsewhereDuringASaveIsNotTakenForAFullStore() {
        val memory = fixtureWith { store ->
            object : BucketStore<Note> by store {
                override fun save(note: Note, key: String?, json: String?, indexes: List<BucketSchema.Index>?) {
                    store.save(note, key, json, indexes)
                    if (json.orEmpty().contains("typed")) database.delete("objects", "key = ?", arrayOf(key))
                }
            }
        }
        memory.addSyncedNote(KEY, "synced")

        memory.bucket.get(KEY).apply { content = "typed" }.save()
        memory.pool.runAll()

        assertEquals(emptySet<String>(), memory.bucket.unsavedKeys.value)
    }

    // Trigger messages can't make SQLite's own full-disk error, so this turns the trigger's into it.
    private fun assertNoTransactionLeft(table: String) {
        val memory = fixtureWith { store ->
            object : BucketStore<Note> by store {
                override fun save(note: Note, key: String?, json: String?, indexes: List<BucketSchema.Index>?) = try {
                    store.save(note, key, json, indexes)
                } catch (exception: SQLiteConstraintException) {
                    throw SQLiteFullException(exception.message)
                }
            }
        }
        memory.addSyncedNote(KEY, "synced")
        database.execSQL("CREATE TRIGGER full BEFORE DELETE ON $table BEGIN SELECT RAISE(ABORT, 'full'); END")

        memory.bucket.get(KEY).apply { content = "typed" }.save()
        memory.pool.runAll()

        assertEquals(setOf(KEY), memory.bucket.unsavedKeys.value)
        val other = thread(isDaemon = true) { database.rawQuery("SELECT key FROM objects", null).use { it.count } }
        other.join(5_000)
        assertFalse("Another thread can't read", other.isAlive)
        assertFalse(database.inTransaction())
    }

    private fun fixtureWith(storeFault: (BucketStore<Note>) -> BucketStore<Note>) =
        NotesBucketFixture(database, BackgroundWrites(), storeFault)

    @Test
    fun whoeverWaitsForTheSavesIsNotHeldUpByAFailedOne() {
        addNote("synced")
        database.fill()
        var runs = 0
        var earlyRuns = 0

        save(TOO_MUCH_TEXT)
        bucket.whenAllStored { earlyRuns++ }
        pool.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, earlyRuns)

        bucket.whenAllStored { runs++ }
        assertEquals(1, runs)

        database.makeRoom()
        bucket.retryFailedSaves()
        pool.runAll()

        // Again, now that the text is in the store.
        assertEquals(2, earlyRuns)
        assertEquals(2, runs)
    }

    private fun assertKept(failure: RuntimeException) {
        val memory = NotesBucketFixture()
        memory.addSyncedNote(KEY, "synced")
        memory.store.beforeSave = { throw failure }
        memory.bucket.get(KEY).apply { content = "typed" }.save()

        memory.pool.runAll()

        assertEquals("typed", memory.bucket.getUnstored(KEY)?.content)
        clearInvocations(memory.channel)
        verify(memory.channel, never()).queueLocalChange(any())
    }

    private fun addNote(content: String, key: String = KEY) = fixture.addSyncedNote(key, content)

    private fun create(content: String) {
        bucket.newObject(KEY).apply { this.content = content }.save()
    }

    private fun save(content: String) {
        bucket.getNewest(KEY).apply { this.content = content }.save()
    }

    private fun allContents() = bucket.allObjects().use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getObject().content) }
    }

    private fun storedContent(): String? = runCatching { bucket.get(KEY).content }.getOrNull()

    private fun replace(value: Any) = JSONObject().put("o", "r").put("v", value)

    private fun remoteChange(patch: JSONObject) = RemoteChange(
        "another-device",
        KEY,
        JSONArray(listOf("change-id")),
        "change-version",
        1,
        2,
        RemoteChange.OPERATION_MODIFY,
        patch,
    )

    private companion object {
        const val KEY = "note"
        const val OTHER_KEY = "other-note"
    }
}
