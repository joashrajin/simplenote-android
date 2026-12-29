package com.automattic.simplenote

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.simperium.client.Bucket
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getNewest
import com.simperium.client.BucketObject
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider.BucketStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Simperium hands the delete of a row to its pool, and its change thread goes on. Here the pool is slow to run it, and
 * the change thread stores the same key again first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeletedAndAddedAgainTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = FakeSimperiumServer()
    private lateinit var app: SyncedApp

    // Run by the thread that is about to delete a row.
    @Volatile
    private var rowDelete: (() -> Unit)? = null

    @After
    fun stopThreads() {
        app.kill()
        server.stop()
    }

    @Test
    fun aNoteDeletedAndAddedAgainElsewhereStays() = assertAddedAgainStays("note")

    @Test
    fun aTagDeletedAndAddedAgainElsewhereStays() = assertAddedAgainStays("tag")

    @Test
    fun aNoteDeletedAddedAgainAndDeletedElsewhereLeavesNoRow() {
        startWithSynced("note")
        app.disconnect()
        changeElsewhere("note", null)
        changeElsewhere("note", "added again")
        changeElsewhere("note", null)
        val pool = app.holdPool()

        app.reconnect()
        app.waitUntil("all three are applied") { appliedVersion("note") == latestVersion("note") }
        pool.releaseAll()

        app.waitUntil("the row is deleted") { row("note") == null && !app.isWriting() }
        restart()
        app.assertSyncedWith(ACCOUNT)
        assertNull(row("note"))
    }

    // The first delete is left out, and the second one has yet to run.
    @Test
    fun aNoteDeletedAgainIsNotReadWhileItsRowIsStillThere() {
        startWithSynced("note")
        app.disconnect()
        changeElsewhere("note", null)
        changeElsewhere("note", "added again")
        changeElsewhere("note", null)
        val pool = app.holdPool()
        app.reconnect()
        app.waitUntil("all three are applied") { appliedVersion("note") == latestVersion("note") }
        val started = CountDownLatch(1)
        val delete = CountDownLatch(1)
        rowDelete = { started.countDown(); delete.await(TIMEOUT_SECONDS, TimeUnit.SECONDS) }

        // One thread runs both, in order.
        pool.release()
        assertTrue(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))

        assertEquals("added again", row("note"))
        assertThrows(BucketObjectMissingException::class.java) { notes().getNewest(KEY) }
        delete.countDown()
        app.waitUntil("the row is deleted") { row("note") == null }
    }

    // As when there was no room for its synced copy.
    @Test
    fun aNoteAddedAgainIsReadWithoutItsSyncedCopy() {
        startWithSynced("note")
        app.disconnect()
        changeElsewhere("note", null)
        changeElsewhere("note", "added again")
        val pool = app.holdPool()
        app.reconnect()
        app.waitUntil("the new one is stored") { row("note") == "added again" }

        app.execSql("DELETE FROM ghosts WHERE simperiumKey = '$KEY'")

        assertEquals("added again", notes().getNewest(KEY).content)
        pool.releaseAll()
    }

    // Deleted here, with another device's change arriving before the pool has deleted the row.
    @Test
    fun aNoteDeletedHereHasNoRowThoughAChangeStoresItAgain() {
        startWithSynced("note")
        val pool = app.holdPool()
        val notes = app.buckets.getValue("note")
        remove(notes)

        server.push(server.account(ACCOUNT), "note", changeElsewhere("note", "changed elsewhere"))
        app.waitUntil("the change is stored") { row("note") == "changed elsewhere" }
        pool.releaseAll()

        app.waitUntil("the row is deleted") { row("note") == null }
    }

    private fun assertAddedAgainStays(bucket: String) {
        startWithSynced(bucket)
        app.disconnect()
        // Both arrive in one message.
        changeElsewhere(bucket, null)
        changeElsewhere(bucket, "added again")
        val pool = app.holdPool()

        app.reconnect()
        app.waitUntil("the new one is stored") { row(bucket) == "added again" }
        pool.releaseAll()

        assertStays(bucket)
        restart()
        assertStays(bucket)
    }

    private fun Semaphore.releaseAll() = release(app.pool.corePoolSize)

    @Suppress("UNCHECKED_CAST")
    private fun notes() = app.buckets.getValue("note") as Bucket<Note>

    private fun assertStays(bucket: String) {
        app.waitUntil("the app is idle") { !app.isWriting() }
        assertEquals("added again", row(bucket))
        app.assertSyncedWith(ACCOUNT)
        assertEquals("added again", app.content(app.buckets.getValue(bucket), KEY))
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : BucketObject> remove(bucket: Bucket<T>) = bucket.remove(bucket.get(KEY) as T)

    private fun startWithSynced(bucket: String) {
        changeElsewhere(bucket, "synced")
        app = syncedApp()
        app.logIn(ACCOUNT)
        app.assertSyncedWith(ACCOUNT)
        app.waitUntil("the download is stored") { !app.isWriting() }
    }

    private fun changeElsewhere(bucket: String, content: String?) = server.await {
        val data = content?.let { JSONObject().put("content", it).put("name", it).put("deleted", false) }
        server.change(server.account(ACCOUNT), bucket, KEY, data)
    }

    private fun restart() {
        app.kill()
        app = syncedApp()
        app.start()
    }

    private fun row(bucket: String): String? = app.database
        .rawQuery(
            "SELECT data FROM objects WHERE bucket = ? AND key = ?",
            arrayOf(app.buckets.getValue(bucket).name, KEY),
        )
        .use { if (it.moveToFirst()) JSONObject(it.getString(0)).getString("content") else null }

    private fun appliedVersion(bucket: String): String? = app.database
        .rawQuery(
            "SELECT changeVersion FROM changeVersions WHERE bucketName = ?",
            arrayOf(app.buckets.getValue(bucket).name),
        )
        .use { if (it.moveToFirst()) it.getString(0) else null }

    private fun latestVersion(bucket: String) = server.await { server.account(ACCOUNT).changeVersion(bucket) }

    private fun syncedApp() = SyncedApp(context, server, storeFault = ::watchedStore)

    @Suppress("UNCHECKED_CAST")
    private fun watchedStore(store: BucketStore<*>): BucketStore<*> {
        val rows = store as BucketStore<Syncable>

        return object : BucketStore<Syncable> by rows {
            override fun delete(note: Syncable) {
                rowDelete?.invoke()
                rows.delete(note)
            }
        }
    }

    companion object {
        private const val ACCOUNT = "me"
        private const val KEY = "gone"
        private const val TIMEOUT_SECONDS = 10L

        @JvmStatic
        @BeforeClass
        fun allowSimperiumKeyStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }
    }
}
