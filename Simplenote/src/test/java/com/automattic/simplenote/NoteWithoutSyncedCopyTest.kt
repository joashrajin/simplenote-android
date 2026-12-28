package com.automattic.simplenote

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getNewest
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketSchema
import com.simperium.client.Ghost
import com.simperium.client.GhostMissingException
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider.BucketStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Which rows without a synced copy the bucket's notes are still read from. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoteWithoutSyncedCopyTest {
    private val server = FakeSimperiumServer()
    private lateinit var app: SyncedApp

    private var heldDelete: CountDownLatch? = null

    @Volatile
    private var isSyncedCopyUnreadable = false

    // Whether the row was still there when the ghosts were emptied.
    @Volatile
    private var rowAtGhostReset: Boolean? = null

    @After
    fun stopThreads() {
        heldDelete?.countDown()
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
    fun aNoteWhoseSyncedCopyCannotBeReadIsNotTakenForOneWithout() {
        start()

        isSyncedCopyUnreadable = true

        assertThrows(BucketObjectMissingException::class.java) { notes().getNewest(KEY) }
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
        override fun delete(note: T) {
            if (note is Note) heldDelete?.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            store.delete(note)
        }
    }

    private fun watchedGhosts(ghosts: GhostStorageProvider) = object : GhostStorageProvider by ghosts {
        override fun getGhost(bucket: Bucket<*>?, key: String?): Ghost {
            if (isSyncedCopyUnreadable && key == KEY) throw GhostMissingException()
            return ghosts.getGhost(bucket, key)
        }

        override fun resetBucket(bucket: Bucket<*>?) {
            if (bucket?.name == Note.BUCKET_NAME) rowAtGhostReset = rowExists()
            ghosts.resetBucket(bucket)
        }
    }

    private fun holdRowDelete(): () -> Unit {
        val latch = CountDownLatch(1)
        heldDelete = latch
        return { latch.countDown() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun notes() = app.buckets.getValue("note") as Bucket<Note>

    // As a note is that lost its synced copy. The guard's stores are not asked, as no server write does this.
    private fun dropSyncedCopy() =
        app.execSql("DELETE FROM ghosts WHERE bucketName = 'note' AND simperiumKey = '$KEY'")

    private fun rowExists() = app.database
        .rawQuery("SELECT 1 FROM objects WHERE bucket = ? AND key = ?", arrayOf("note", KEY))
        .use { it.moveToFirst() }

    private fun hasSyncedCopy() = app.database
        .rawQuery("SELECT 1 FROM ghosts WHERE bucketName = ? AND simperiumKey = ?", arrayOf("note", KEY))
        .use { it.moveToFirst() }

    private fun waitWithoutTheMainThread(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS)
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting until $what" }
            Thread.sleep(10)
        }
    }

    private fun push(data: JSONObject?) {
        val change = server.await { server.change(server.account(ACCOUNT), "note", KEY, data) }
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
        const val TIMEOUT_SECONDS = 30L

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }
    }
}
