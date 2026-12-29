package com.automattic.simplenote.models

import android.app.Application
import android.database.sqlite.SQLiteFullException
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import com.simperium.client.RemoteChange
import com.simperium.util.JSONDiff
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Changes from the server against saves of the write queue. The test runs the pool's tasks, Simperium's callbacks and
 * the queue's own writes one at a time, in the order that each case needs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoteWriteQueueCarryTest {
    private val writes = Writes()
    private val fixture = NotesBucketFixture(changeThreadWrites = writes)
    private val bucket = fixture.bucket
    private val pool = fixture.pool
    private val queue = (bucket.schema as Note.Schema).writeQueue!!

    @Test
    fun aSaveStoredBeforeALateWriteOfTheCarriedOneIsStoredAgain() {
        addNote("one")
        edit { content = "one\ntwo" }
        val first = runUnreported()
        var next: Note? = null
        writes.beforeStore = { next = saveAndStoreNext(first) }

        applyFromServer(2) { put("content", "zero\none") }
        finishChange()
        // The next save's own, which Simperium can only make once the change is done.
        queue.onLocalQueueChange(bucket, setOf(KEY))
        queue.onSaveObject(bucket, next)

        assertEquals("zero\none\ntwo\nthree", fixture.storedContent(KEY))
    }

    @Test
    fun aSaveStoredBeforeALateWriteForAQueuedChangeIsStoredAgain() {
        addNote("one")
        edit { content = "one\ntwo" }
        val first = runUnreported()
        applyFromServer(2) { put("content", "zero\none") }
        finishChange()
        var next: Note? = null
        writes.beforeStore = { next = saveAndStoreNext(first) }

        queue.onLocalQueueChange(bucket, setOf(KEY))
        queue.onLocalQueueChange(bucket, setOf(KEY))
        queue.onSaveObject(bucket, next)

        assertEquals("zero\none\ntwo\nthree", fixture.storedContent(KEY))
    }

    /** Runs the pool's next save without its report to the queue, and returns the note that it stored. */
    private fun runUnreported(): Note {
        var written: Note? = null
        fixture.store.beforeSave = { written = it }
        bucket.removeOnSaveObjectListener(queue)
        pool.runNext()
        bucket.addOnSaveObjectListener(queue)
        fixture.store.beforeSave = {}
        return written!!
    }

    // A save made now, handed over as [first] is reported, and stored but not reported.
    private fun saveAndStoreNext(first: Note): Note {
        edit { content = "$content\nthree" }
        queue.onSaveObject(bucket, first)
        return runUnreported()
    }

    @Test
    fun aSaveReadAfterTheSyncedCopyWasStoredGetsAChangeThatCannotBeApplied() {
        leaveAnEditThatTheChangeCannotBeAppliedTo()
        val tagsAsQueued = ArrayList<List<String>>()
        // Simperium queues a stored save's change before it reports the save.
        whenever(fixture.channel.queueLocalChange(KEY)).thenAnswer {
            queue.onLocalQueueChange(bucket, setOf(KEY))
            tagsAsQueued.add(stored().tags)
            null
        }
        fixture.ghosts.afterSave = {
            fixture.ghosts.afterSave = {}
            edit { content = "one\ntwo\nthree" }
        }

        applyFromServer(2) { sameDeletionAndATag() }
        finishChange()
        pool.runAll()

        assertEquals(listOf("remote"), stored().tags)
        assertEquals("one\ntwo\nthree", stored().content)
        assertEquals(List(tagsAsQueued.size) { listOf("remote") }, tagsAsQueued)
    }

    @Test
    fun aSaveThatFailsBeforeTheChangeIsDoneStillGetsIt() {
        addNote("one")
        edit { content = "one\ntwo" }

        applyFromServer(2) { put("content", "zero\none") }
        failTheNextSave()
        finishChange()
        makeRoomAndRetry()

        assertEquals("zero\none\ntwo", stored().content)
        assertEquals("notes", 1, fixture.store.rows.size)
    }

    @Test
    fun aSaveThatFailsBeforeAChangeThatCannotBeAppliedIsDoneStillGetsIt() {
        leaveAnEditThatTheChangeCannotBeAppliedTo()
        edit { content = "one\ntwo\nthree" }

        applyFromServer(2) { sameDeletionAndATag() }
        failTheNextSave()
        finishChange()
        makeRoomAndRetry()

        assertEquals(listOf("remote"), stored().tags)
        assertEquals("one\ntwo\nthree", stored().content)
        assertEquals("notes", 1, fixture.store.rows.size)
    }

    // The app can't apply a deletion again to a row that has made it.
    private fun leaveAnEditThatTheChangeCannotBeAppliedTo() {
        addNote("one\nmilk and bread\ntwo")
        edit { content = "one\ntwo" }
        pool.runAll()
    }

    private fun JSONObject.sameDeletionAndATag() {
        put("content", "one\ntwo")
        put("tags", list("remote"))
    }

    private fun failTheNextSave() {
        writes.isFull = true
        fixture.store.beforeSave = { throw SQLiteFullException("database or disk is full") }
        pool.runNext()
    }

    private fun makeRoomAndRetry() {
        writes.isFull = false
        fixture.store.beforeSave = {}
        bucket.retryFailedSaves()
        pool.runAll()
    }

    // Another device's change can be under ours, when the server made ours from an older version than the app has.
    @Test
    fun aPinAndTrashTakenBackStaySoInTheStoredNoteOnAnotherDevicesChange() {
        addNote("title")
        writes.ownChanges[2] = 0

        applyFromServer(2) { pinnedAndTrashed() }
        finishChange()

        assertNotPinnedOrTrashed()
    }

    @Test
    fun aTrashTakenBackStaysSoInTheStoredNote() {
        addNote("title")
        writes.ownChanges[2] = 1

        applyFromServer(2) { pinnedAndTrashed() }
        finishChange()

        assertNotPinnedOrTrashed()
    }

    @Test
    fun aPinAndTrashTakenBackStaySoInAWaitingSaveOnAnotherDevicesChange() {
        addNote("title")
        edit {
            isPinned = true
            isDeleted = true
        }
        pool.runAll()
        edit {
            isPinned = false
            isDeleted = false
        }
        writes.ownChanges[2] = 0

        applyFromServer(2) { pinnedAndTrashed() }
        finishChange()
        pool.runAll()

        assertNotPinnedOrTrashed()
    }

    private fun JSONObject.pinnedAndTrashed() {
        put("systemTags", list("pinned"))
        put("deleted", true)
    }

    private fun assertNotPinnedOrTrashed() {
        assertFalse("pinned", stored().isPinned)
        assertFalse("in the trash", stored().isDeleted)
    }

    @Test
    fun aCarriedNoteCanBeAskedForItsTagsTwiceAndGainsNoEmptyList() {
        addNote("one")
        fixture.ghosts.saveGhost(bucket, Ghost(KEY, 1, JSONObject().put("content", "one")))
        edit { content = "one\ntwo" }
        applyFromServer(2) { put("content", "zero\none") }
        finishChange()
        val note = bucket.getNewest(KEY)

        assertFalse("an empty list would be sent", note.diffableValue.has("tags"))
        note.tags
        assertEquals(emptyList<String>(), note.tags)
    }

    private fun addNote(content: String) = fixture.addSyncedNote(KEY, content)

    private fun edit(change: Note.() -> Unit) = bucket.getNewest(KEY).apply(change).save()

    /** Applies the server's change to [version] as Simperium does, up to the report that it is done. */
    private fun applyFromServer(version: Int, edit: JSONObject.() -> Unit) {
        val before = bucket.getGhost(KEY).diffableValue
        val after = JSONObject(before.toString()).apply(edit)
        bucket.applyRemoteChange(
            RemoteChange(
                "another-device",
                KEY,
                JSONArray(listOf("change-$version")),
                "change-version-$version",
                version - 1,
                version,
                RemoteChange.OPERATION_MODIFY,
                JSONDiff.diff(before, after).getJSONObject("v"),
            )
        )
    }

    private fun finishChange() = bucket.notifyOnSyncObjectListeners(KEY)

    private fun stored() = bucket.get(KEY)

    private fun list(vararg entries: String) = JSONArray(entries.toList())

    private class Writes : ChangeThreadWrites {
        lateinit var rows: MutableMap<String, String>
        var isFull = false

        /** Runs once, after the next write has taken the note's text and before it stores that. */
        var beforeStore: (() -> Unit)? = null

        /** The version that our own change was made from, by the version that it made. */
        val ownChanges = HashMap<Int, Int>()

        override fun pauseSync(isPaused: Boolean) = Unit

        override fun store(bucket: Bucket<Note>, note: Note) {
            val json = note.diffableValue.toString()
            beforeStore?.also { beforeStore = null }?.invoke()
            if (!isFull) rows[note.simperiumKey] = json
        }

        override fun sendAgainIfUnanswered(bucket: Bucket<Note>, key: String) = Unit

        override fun sourceOfOwnChange(bucket: Bucket<Note>, key: String, version: Int): Int? = ownChanges[version]

        override fun isDeletedByServer(key: String) = false

        override fun answerBeingStored(bucket: Bucket<Note>, key: String): Ghost? = null
    }

    init {
        writes.rows = fixture.store.rows
    }

    companion object {
        private const val KEY = "note"
    }
}
