package com.automattic.simplenote.models

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.TOO_MUCH_TEXT
import com.automattic.simplenote.fill
import com.automattic.simplenote.makeRoom
import com.simperium.client.RemoteChange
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
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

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
        assertEquals(3, waitFor(19))
        assertEquals(4, waitFor(1))

        memory.store.beforeSave = {}
        waitFor(40)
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
    fun aDeleteForGoodElsewhereDropsTheFailedSave() {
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
        assertEquals("synced", storedContent())
    }

    @Test
    fun aChangeFromAnotherDeviceIsMergedIntoTheFailedSave() {
        addNote("one\ntwo\nthree\n")
        database.fill()
        save("one\ntwo\nthree\n$TOO_MUCH_TEXT")
        pool.runAll()

        database.makeRoom()
        bucket.applyRemoteChange(
            remoteChange(
                JSONObject().put(Note.TAGS_PROPERTY, replace(JSONArray(listOf("remote"))))
                    .put(Note.SYSTEM_TAGS_PROPERTY, replace(JSONArray(listOf("pinned"))))
                    .put(Note.CONTENT_PROPERTY, JSONObject().put("o", "d").put("v", "-3\t+ONE\t=11"))
                    .put(Note.DELETED_PROPERTY, replace(true))
            )
        )
        pool.runAll()

        val stored = bucket.get(KEY)
        assertEquals("ONE\ntwo\nthree\n$TOO_MUCH_TEXT", stored.content)
        assertEquals(listOf("remote"), stored.tags)
        assertTrue(stored.isPinned)
        assertTrue(stored.isDeleted)
        assertNull(bucket.getUnstored(KEY))
    }

    @Test
    fun aChangeThatCannotBeAppliedDoesNotDropAFailedSaveWhoseRowWasWritten() {
        val memory = NotesBucketFixture()
        memory.addSyncedNote(KEY, "synced")
        memory.store.beforeSave = { note ->
            memory.store.rows[KEY] = note.diffableValue.toString()
            throw SQLiteFullException("full")
        }
        memory.bucket.get(KEY).apply { content = "typed" }.save()
        memory.pool.runAll()
        memory.store.beforeSave = {}

        assertThrows(Exception::class.java) {
            memory.bucket.applyRemoteChange(
                remoteChange(
                    JSONObject().put(Note.CONTENT_PROPERTY, JSONObject().put("o", "d").put("v", "=99"))
                )
            )
        }
        memory.bucket.retryFailedSaves()
        memory.pool.runAll()

        assertEquals(emptySet<String>(), memory.bucket.unsavedKeys.value)
        verify(memory.channel).queueLocalChange(KEY)
    }

    @Test
    fun aRewriteElsewhereThatSimperiumCannotMergeKeepsBothOnceEach() {
        val synced = "Title\nbuy milk today"
        val rewrite = "Title\n" + "Something else altogether. ".repeat(40)
        addNote(synced)
        // An unsent edit that is stored, and a later one that finds no room.
        save("Title\nbuy bread today")
        pool.runAll()
        database.fill()
        save("Title\nbuy bread today\n$TOO_MUCH_TEXT")
        pool.runAll()
        database.makeRoom()

        val delta = "-${synced.length}\t+" + rewrite.replace("\n", "%0A")
        bucket.applyRemoteChange(
            remoteChange(JSONObject().put(Note.CONTENT_PROPERTY, JSONObject().put("o", "d").put("v", delta)))
        )
        pool.runAll()

        val contents = bucket.allObjects().use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getObject().content) }
        }
        assertEquals(listOf(rewrite, "Title\nbuy bread today\n$TOO_MUCH_TEXT").sorted(), contents.sorted())
    }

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
