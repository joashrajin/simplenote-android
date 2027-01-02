package com.automattic.simplenote

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.simperium.client.Change
import com.simperium.client.Channel
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch

/** An edit that was stored while the process died before its change was queued. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UnsentEditTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = FakeSimperiumServer()
    private val apps = ArrayList<SyncedApp>()

    /** Stands for a process that is gone before the queue's commit. */
    @Volatile
    private var isQueueingLost = false

    /** Holds the next queue commit for good, as if the process had ended there. */
    @Volatile
    private var diesBeforeQueueing: CountDownLatch? = null

    private lateinit var app: SyncedApp

    @Before
    fun logIn() {
        app = newApp()
        app.logIn(ACCOUNT)
        save("one")
        app.waitUntil("the server has the note") { serverContent() == "one" }
        app.assertSyncedWith(ACCOUNT)
    }

    @After
    fun tearDown() = apps.forEach { it.kill() }

    @Test
    fun anEditThatWasNeverQueuedIsSentAfterARestart() {
        editAndDie("two")

        restart()

        app.waitUntil("the edit is on the server") { serverContent() == "two" }
        app.assertSyncedWith(ACCOUNT)
        assertEquals(0, marks())
    }

    @Test
    fun aNewNoteThatWasNeverQueuedIsSentAfterARestart() {
        editAndDie("new", "another")

        restart()

        app.waitUntil("the note is on the server") { serverContent("another") == "new" }
    }

    @Test
    fun anEditBehindAnUnansweredChangeReachesTheServer() {
        server.holdsChanges = true
        save("two")
        app.waitUntil("the change was sent") { app.sentChanges("note").isNotEmpty() }
        editAndDie("three")
        server.holdsChanges = false

        restart()

        app.waitUntil("the edit is on the server") { serverContent() == "three" }
    }

    @Test
    fun anEditIsMergedWithOneMadeElsewhereWhileTheProcessWasGone() {
        save("one\ntwo\n")
        // The save is made on another thread, so first wait for it to get there.
        app.waitUntil("the server has both lines") { serverContent() == "one\ntwo\n" }
        app.assertSyncedWith(ACCOUNT)
        editAndDie("one, here\ntwo\n")
        changeElsewhere("one\ntwo, elsewhere\n")

        restart()

        app.waitUntil("both edits are on the server") { serverContent() == "one, here\ntwo, elsewhere\n" }
        app.assertSyncedWith(ACCOUNT)
    }

    @Test
    fun aSaveStoredOverAChangeFromElsewhereIsNotSentAfterARestart() {
        save("one\ntwo\n")
        app.waitUntil("the server has both lines") { serverContent() == "one\ntwo\n" }
        app.assertSyncedWith(ACCOUNT)

        // The save waits in the pool while another device's change is stored, then lands on top of it.
        val pool = app.holdPool()
        save("one, here\ntwo\n")
        changeElsewhere("one\ntwo, elsewhere\n")
        app.waitUntil("the two are merged") { app.content(KEY) == "one, here\ntwo, elsewhere\n" }
        app.disconnect()
        diesBeforeQueueing = CountDownLatch(1)
        pool.release(app.pool.corePoolSize)
        app.waitUntil("the save has landed") { diesBeforeQueueing?.count == 0L }
        assertEquals("one, here\ntwo\n", app.content(KEY))
        app.kill()
        diesBeforeQueueing = null

        restart()
        save("after", "another")

        app.waitUntil("the queue has been sent") { serverContent("another") == "after" }
        assertEquals("one\ntwo, elsewhere\n", serverContent())
    }

    @Test
    fun aQueuedEditIsNotQueuedAgain() {
        app.disconnect()
        save("two")
        app.waitUntil("the change is queued") { app.storedChanges("note").second.isNotEmpty() }
        val queued = app.storedChanges("note").second
        // As if the trigger that drops the mark hadn't run.
        app.execSql(
            "INSERT INTO unsent_edits SELECT bucketName, simperiumKey, version FROM ghosts " +
                "WHERE bucketName = 'note' AND simperiumKey = '$KEY'",
        )
        app.kill()

        restart(connects = false)

        assertEquals(queued, app.storedChanges("note").second)
        assertEquals(0, marks())
    }

    @Test
    fun aMarkIsNotSentOnceTheSyncedCopyHasMoved() {
        editAndDie("two")
        app.execSql("UPDATE ghosts SET version = version + 1 WHERE bucketName = 'note' AND simperiumKey = '$KEY'")

        restart(connects = false)

        assertEquals(emptySet<String>(), app.storedChanges("note").second)
    }

    @Test
    fun aMarkIsNotSentForARowThatNeverGotItsSyncedCopy() {
        editAndDie("two")
        app.execSql("CREATE TABLE IF NOT EXISTS unwritten_rows (bucket, key, version)")
        app.execSql("INSERT INTO unwritten_rows VALUES ('note', '$KEY', 1)")

        restart(connects = false)

        assertEquals(emptySet<String>(), app.storedChanges("note").second)
    }

    @Test
    fun aRowThatDiffersWithoutAMarkIsNotSent() {
        app.disconnect()
        app.execSql("UPDATE objects SET data = '{\"content\":\"left over\"}' WHERE bucket = 'note' AND key = '$KEY'")
        app.kill()

        restart(connects = false)

        assertEquals(emptySet<String>(), app.storedChanges("note").second)
    }

    @Test
    fun aNoteThatIsGoneIsNotBroughtBack() {
        editAndDie("two")
        app.execSql("DELETE FROM objects WHERE bucket = 'note' AND key = '$KEY'")
        app.execSql("DELETE FROM ghosts WHERE bucketName = 'note' AND simperiumKey = '$KEY'")

        restart(connects = false)

        assertEquals(emptySet<String>(), app.storedChanges("note").second)
    }

    @Test
    fun aLogoutForgetsTheMarks() {
        editAndDie("two")
        restart(connects = false)
        app.execSql("INSERT INTO unsent_edits VALUES ('note', '$KEY', 1)")

        app.logOut()

        assertEquals(0, marks())
    }

    private fun newApp() = SyncedApp(context, server, queueFault = ::losing).also { apps.add(it) }

    private fun losing(queue: Channel.Serializer) = object : Channel.Serializer by queue {
        override fun onQueueChange(change: Change) {
            diesBeforeQueueing?.let {
                it.countDown()
                // Until the pool is shut down.
                Thread.sleep(Long.MAX_VALUE)
            }
            if (!isQueueingLost) queue.onQueueChange(change)
        }
    }

    private fun save(content: String, key: String = KEY) {
        val bucket = app.buckets.getValue("note")
        val note = runCatching { bucket.get(key) }.getOrElse { bucket.newObject(key) }
        note.setProperty("content", content)
        note.save()
    }

    private fun changeElsewhere(content: String) {
        val change = server.await {
            val account = server.account(ACCOUNT)
            val data = JSONObject(account.entitiesOf("note").getValue(KEY).data.toString()).put("content", content)
            server.change(account, "note", KEY, data)
        }
        server.push(server.account(ACCOUNT), "note", change)
    }

    private fun editAndDie(content: String, key: String = KEY) {
        app.disconnect()
        isQueueingLost = true
        save(content, key)
        app.waitUntil("the edit is stored") { app.content(key) == content && !app.isWriting() }
        app.kill()
        isQueueingLost = false
    }

    private fun restart(connects: Boolean = true) {
        app = newApp()
        if (connects) app.start()
    }

    private fun serverContent(key: String = KEY): String? = server.await {
        server.account(ACCOUNT).entitiesOf("note")[key]?.data?.let { data: JSONObject -> data.getString("content") }
    }

    private fun marks(): Int = app.database.rawQuery("SELECT count(*) FROM unsent_edits", null).use {
        it.moveToFirst()
        it.getInt(0)
    }

    companion object {
        private const val ACCOUNT = "someone@example.com"
        private const val KEY = "note-key"
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        // Simperium's client loads a key store of a version that Robolectric's Bouncy Castle refuses by default.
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
