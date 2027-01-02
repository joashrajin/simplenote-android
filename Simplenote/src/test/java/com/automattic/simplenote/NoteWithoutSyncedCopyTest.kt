package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteFullException
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.changeNotes
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.models.getNewestOf
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.repositories.CollaboratorsActionResult
import com.automattic.simplenote.repositories.SimperiumCollaboratorsRepository
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketSchema
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider.BucketStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** Which rows without a synced copy the bucket's notes are still read from. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoteWithoutSyncedCopyTest {
    private val server = FakeSimperiumServer()
    private lateinit var app: SyncedApp

    private var heldDelete: CountDownLatch? = null

    @Volatile
    private var heldSave: CountDownLatch? = null

    @Volatile
    private var failsNextDelete = false

    // Whether the row was still there when the ghosts were emptied.
    @Volatile
    private var rowAtGhostReset: Boolean? = null

    @After
    fun stopThreads() {
        heldDelete?.countDown()
        heldSave?.countDown()
        app.kill()
        server.stop()
    }

    @Test
    fun aNoteWithoutASyncedCopyIsReadFromItsRow() {
        start()
        dropSyncedCopy()

        assertEquals("synced", notes().getNewest(KEY).content)
    }

    @Test
    fun aSaveOfItIsSentAndIsThereAfterARestart() {
        start()
        dropSyncedCopy()
        app.awaitSleep("note")
        app.disconnect()

        notes().getNewest(KEY).apply { content = "typed" }.save()
        app.waitUntil("the save is queued") { app.queuedChanges("note").size == 1 }
        app.kill()
        app = syncedApp()
        app.start()

        app.waitUntil("the text reaches the server") { serverContent() == "typed" }
        assertEquals("typed", app.content(notes(), KEY))
    }

    @Test
    fun aNoteDeletedElsewhereIsNotReadWhileItsRowIsStillThere() {
        start()
        val release = holdRowDelete()

        deleteElsewhere()
        waitWithoutTheMainThread("the synced copy is gone") { !hasSyncedCopy() }

        assertTrue(rowExists())
        assertThrows(BucketObjectMissingException::class.java) { notes().getNewest(KEY) }

        release()
        app.waitUntil("the row is gone") { !rowExists() }
        assertThrows(BucketObjectMissingException::class.java) { notes().getNewest(KEY) }
    }

    @Test
    fun aNoteDeletedHereIsNotReadWhileItsRowIsStillThere() {
        start()
        dropSyncedCopy()
        val release = holdRowDelete()

        notes().getNewest(KEY).delete()

        assertTrue(rowExists())
        assertThrows(BucketObjectMissingException::class.java) { notes().getNewest(KEY) }

        release()
        app.waitUntil("the row is gone") { !rowExists() }
    }

    @Test
    fun aNoteMadeAgainElsewhereIsReadAgain() {
        start()
        deleteElsewhere()
        app.waitUntil("the row is gone") { !rowExists() && !hasSyncedCopy() }

        push(JSONObject().put("content", "made again"))
        app.waitUntil("it is stored") { app.content(notes(), KEY) == "made again" }
        dropSyncedCopy()

        assertEquals("made again", notes().getNewest(KEY).content)
    }

    @Test
    fun aRowThatAnotherDevicesChangeBringsBackAfterADeletionIsRead() {
        start()
        app.disconnect()
        notes().getNewest(KEY).delete()
        app.waitUntil("the row is deleted") { !rowExists() }
        changeElsewhere("changed elsewhere")

        app.reconnect()

        // The change stores the row again, and the answer to the deletion then takes only the synced copy.
        app.waitUntil("the deletion is answered") {
            serverContent() == null && !hasSyncedCopy() && app.allWaitingChanges().isEmpty()
        }
        assertEquals("changed elsewhere", notes().getNewest(KEY).content)
    }

    @Test
    fun aNoteWhoseSyncedCopyIsTooLongToReadCountsAsMissing() {
        start()

        app.execSql(
            "UPDATE ghosts SET payload = '{\"content\":\"' || hex(zeroblob(2000000)) || '\"}' " +
                "WHERE bucketName = 'note' AND simperiumKey = '$KEY'"
        )

        assertThrows(BucketObjectMissingException::class.java) { notes().getNewest(KEY) }
    }

    @Test
    fun aRowThatALateSaveWritesAfterADeletionElsewhereIsRead() {
        start()
        val held = notes().getNewest(KEY)
        deleteElsewhere()
        app.waitUntil("the deletion is stored") { !rowExists() && !hasSyncedCopy() && !app.isWriting() }

        saveLate(held)

        assertEquals("late", notes().getNewest(KEY).content)
    }

    @Test
    fun aHeldNoteDoesNotTakeAStoredRowWrittenAfterADeletionElsewhere() {
        start()
        val held = notes().getNewest(KEY)
        deleteElsewhere()
        app.waitUntil("the deletion is stored") { !rowExists() && !hasSyncedCopy() && !app.isWriting() }

        saveLate(held)
        app.waitUntil("the save is reported") { notes().getUnstored(KEY) == null }

        assertThrows(BucketObjectMissingException::class.java) { notes().getNewestOf(held) }
    }

    @Test
    fun aHeldNoteDoesNotTakeASaveStillOnItsWayAfterADeletionElsewhere() {
        start()
        val held = notes().getNewest(KEY)
        deleteElsewhere()
        app.waitUntil("the deletion is stored") { !rowExists() && !hasSyncedCopy() && !app.isWriting() }
        val release = holdRowSave()

        held.content = "late"
        held.save()

        assertEquals("late", notes().getUnstored(KEY)?.content)
        assertThrows(BucketObjectMissingException::class.java) { notes().getNewestOf(held) }
        release()
    }

    @Test
    fun aChangeToManyNotesLeavesOutARowWrittenAfterADeletionElsewhere() {
        server.await { server.change(server.account(ACCOUNT), "note", OTHER, JSONObject().put("content", "synced")) }
        start()
        val held = listOf(KEY, OTHER).associateWith { notes().getNewest(it) }
        val changed = mutableListOf<String>()

        // Every note is read before the first change. The other one is deleted elsewhere, and saved late, in that.
        notes().changeNotes(notes().query(), includeUnstored = false, isWanted = { true }) { note ->
            changed.add(note.simperiumKey)
            if (changed.size == 1) {
                val other = held.keys.single { it != note.simperiumKey }
                push(null, other)
                app.waitUntil("the deletion is stored") {
                    !rowExists(other) && !hasSyncedCopy(other) && !app.isWriting()
                }
                saveLate(held.getValue(other))
            }
        }

        assertEquals(1, changed.size)
    }

    @Test
    fun aChangeToManyNotesTakesOneWithoutASyncedCopy() {
        start()
        dropSyncedCopy()
        val changed = mutableListOf<String>()

        notes().changeNotes(notes().query(), includeUnstored = false, isWanted = { true }) {
            changed.add(it.simperiumKey)
        }

        assertEquals(listOf(KEY), changed)
    }

    @Test
    fun aRowWrittenAfterADeletionElsewhereIsDeletedToItsCollaborators() = runBlocking {
        start()
        val held = notes().getNewest(KEY)
        deleteElsewhere()
        app.waitUntil("the deletion is stored") { !rowExists() && !hasSyncedCopy() && !app.isWriting() }
        saveLate(held)
        app.waitUntil("the save is reported") { notes().getUnstored(KEY) == null }
        val collaborators = SimperiumCollaboratorsRepository(notes(), Dispatchers.Unconfined)

        val result = collaborators.addCollaborator(KEY, "them@example.com")

        assertEquals(CollaboratorsActionResult.NoteDeleted, result)
    }

    @Test
    fun aRowDeleteThatRunsBeforeTheMarkLeavesNone() {
        start()
        val held = notes().getNewest(KEY)
        waitForRowDeleteWhereItIsHandedOver()
        deleteElsewhere()
        app.waitUntil("the deletion is stored") { !rowExists() && !hasSyncedCopy() && !app.isWriting() }

        saveLate(held)

        assertEquals("late", notes().getNewest(KEY).content)
    }

    @Test
    fun aRowThatStaysBecauseItsDeleteFailedIsRead() {
        start()
        // The synced copy goes first. A failed delete keeps it too, if the delete is first.
        val release = holdRowDelete()
        failsNextDelete = true

        deleteElsewhere()
        waitWithoutTheMainThread("the synced copy is gone") { !hasSyncedCopy() }
        release()
        app.waitUntil("the delete is over") { !failsNextDelete && !app.isWriting() }

        assertTrue(rowExists())
        assertEquals("synced", notes().getNewest(KEY).content)
    }

    @Test
    fun aDeletionElsewhereAfterARefusedOneHereIsStillMarked() {
        start()
        // The row stays, as it does when there is no room to delete it, and the server refuses the deletion.
        failsNextDelete = true
        server.maxChangeLength = 0
        notes().getNewest(KEY).delete()
        app.waitUntil("the deletion is refused") { server.sizeRefusals == 1 && app.allWaitingChanges().isEmpty() }
        assertTrue(rowExists() && hasSyncedCopy())
        val release = holdRowDelete()

        deleteElsewhere()
        waitWithoutTheMainThread("the synced copy is gone") { !hasSyncedCopy() }

        assertTrue(rowExists())
        assertThrows(BucketObjectMissingException::class.java) { notes().getNewest(KEY) }
        release()
    }

    @Test
    fun aLogoutEmptiesTheRowsBeforeTheSyncedCopies() {
        start()

        app.logOut()

        assertEquals(false, rowAtGhostReset)
        assertThrows(BucketObjectMissingException::class.java) { notes().getNewest(KEY) }
    }

    private fun start() {
        server.await {
            server.change(server.account(ACCOUNT), "note", KEY, JSONObject().put("content", "synced"))
        }
        app = syncedApp()
        app.logIn(ACCOUNT)
        // Simperium indexes the bucket again in every process and then reports INDEX, after which a note deleted here
        // no longer counts as surely deleted.
        Thread.getAllStackTraces().keys.filter { it.name == "note-reindexer" }.forEach {
            it.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS))
            check(!it.isAlive) { "Timed out waiting until the notes are indexed" }
        }
        app.assertSyncedWith(ACCOUNT)
        // The download stores the note twice, and the second one can still be on its way.
        app.waitUntil("the download is stored") { !app.isWriting() }
    }

    private fun syncedApp() = SyncedApp(
        ApplicationProvider.getApplicationContext<Application>(),
        server,
        storeFault = { holdingStore(it) },
        ghostFault = ::watchedGhosts,
    )

    private fun <T : Syncable> holdingStore(store: BucketStore<T>) = object : BucketStore<T> by store {
        override fun save(note: T, key: String?, json: String?, indexes: List<BucketSchema.Index>?) {
            if (note is Note) heldSave?.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            store.save(note, key, json, indexes)
        }

        override fun delete(note: T) {
            if (note is Note) {
                heldDelete?.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (failsNextDelete) {
                    failsNextDelete = false
                    throw SQLiteFullException()
                }
            }
            store.delete(note)
        }
    }

    private fun watchedGhosts(ghosts: GhostStorageProvider) = object : GhostStorageProvider by ghosts {
        override fun resetBucket(bucket: Bucket<*>?) {
            if (bucket?.name == Note.BUCKET_NAME) rowAtGhostReset = rowExists()
            ghosts.resetBucket(bucket)
        }
    }

    private fun holdRowSave(): () -> Unit {
        val latch = CountDownLatch(1)
        heldSave = latch
        return { latch.countDown() }
    }

    private fun holdRowDelete(): () -> Unit {
        val latch = CountDownLatch(1)
        heldDelete = latch
        return { latch.countDown() }
    }

    // Has the change thread wait for the row delete that it hands over, so that it is over before the synced copy goes.
    private fun waitForRowDeleteWhereItIsHandedOver() {
        val executor = ReflectionHelpers.getField<Executor>(notes(), "mExecutor")
        ReflectionHelpers.setField(notes(), "mExecutor", Executor { task ->
            val done = CountDownLatch(1)
            executor.execute {
                task.run()
                done.countDown()
            }
            if (Thread.currentThread().name.startsWith("simperium.")) {
                check(done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "Timed out waiting for the row delete" }
            }
        })
    }

    private fun saveLate(held: Note) {
        held.content = "late"
        held.save()
        app.waitUntil("the row is written") { rowExists(held.simperiumKey) }
        app.waitUntil("the save is over") { !app.isWriting() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun notes() = app.buckets.getValue("note") as Bucket<Note>

    // As a note is that lost its synced copy. The guard's stores are not asked, as no server write does this.
    private fun dropSyncedCopy() =
        app.execSql("DELETE FROM ghosts WHERE bucketName = 'note' AND simperiumKey = '$KEY'")

    private fun rowExists(key: String = KEY) = app.database
        .rawQuery("SELECT 1 FROM objects WHERE bucket = ? AND key = ?", arrayOf("note", key))
        .use { it.moveToFirst() }

    private fun hasSyncedCopy(key: String = KEY) = app.database
        .rawQuery("SELECT 1 FROM ghosts WHERE bucketName = ? AND simperiumKey = ?", arrayOf("note", key))
        .use { it.moveToFirst() }

    private fun waitWithoutTheMainThread(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS)
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting until $what" }
            Thread.sleep(10)
        }
    }

    private fun push(data: JSONObject?, key: String = KEY) {
        val change = server.await { server.change(server.account(ACCOUNT), "note", key, data) }
        server.push(server.account(ACCOUNT), "note", change)
    }

    private fun deleteElsewhere() = push(null)

    private fun changeElsewhere(content: String) = server.await {
        server.change(server.account(ACCOUNT), "note", KEY, JSONObject().put("content", content))
    }

    private fun serverContent(): String? = server.await {
        server.account(ACCOUNT).entitiesOf("note")[KEY]?.data?.getString("content")
    }

    private companion object {
        const val ACCOUNT = "me"
        const val KEY = "typed"
        const val OTHER = "other"
        const val TIMEOUT_SECONDS = 30L

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }
    }
}
