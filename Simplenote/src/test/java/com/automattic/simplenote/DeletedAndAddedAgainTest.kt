package com.automattic.simplenote

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.simperium.client.Bucket
import com.simperium.client.BucketObject
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
        val release = app.holdPool()

        app.reconnect()
        app.waitUntil("all three are applied") { appliedVersion("note") == latestVersion("note") }
        release()

        app.waitUntil("the row is deleted") { row("note") == null && !app.isWriting() }
        restart()
        app.assertSyncedWith(ACCOUNT)
        assertNull(row("note"))
    }

    // Deleted here, with another device's change arriving before the pool has deleted the row.
    @Test
    fun aNoteDeletedHereHasNoRowThoughAChangeStoresItAgain() {
        startWithSynced("note")
        val release = app.holdPool()
        val notes = app.buckets.getValue("note")
        remove(notes)

        server.push(server.account(ACCOUNT), "note", changeElsewhere("note", "changed elsewhere"))
        app.waitUntil("the change is stored") { row("note") == "changed elsewhere" }
        release()

        app.waitUntil("the row is deleted") { row("note") == null }
    }

    private fun assertAddedAgainStays(bucket: String) {
        startWithSynced(bucket)
        app.disconnect()
        // Both arrive in one message.
        changeElsewhere(bucket, null)
        changeElsewhere(bucket, "added again")
        val release = app.holdPool()

        app.reconnect()
        app.waitUntil("the new one is stored") { row(bucket) == "added again" }
        release()

        assertStays(bucket)
        restart()
        assertStays(bucket)
    }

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

    private fun syncedApp() = SyncedApp(context, server)

    companion object {
        private const val ACCOUNT = "me"
        private const val KEY = "gone"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumKeyStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }
    }
}
