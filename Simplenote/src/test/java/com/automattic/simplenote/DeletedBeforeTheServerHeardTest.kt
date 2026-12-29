package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.RobolectricTestSync.settle
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getNewest
import com.simperium.client.Bucket
import com.simperium.client.Change
import com.simperium.client.Channel
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration

/** A note deleted here while offline, which another device changes before the server hears of the deletion. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeletedBeforeTheServerHeardTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = FakeSimperiumServer()
    private lateinit var app: SyncedApp
    private var second: SyncedApp? = null

    @Volatile
    private var isQueueFull = false

    @After
    fun stopThreads() {
        app.kill()
        second?.kill()
        server.stop()
    }

    @Test
    fun anEditMadeBeforeTheDeletionIsConfirmedIsSent() {
        deleteOfflineAndChangeElsewhere()
        comeBack { restart() }
        type("typed since")

        answer()

        assertSentAndKept("typed since")
        assertEquals(1, additions())
    }

    @Test
    fun anEditMadeBeforeTheDeletionIsConfirmedIsSentAfterAReconnect() {
        deleteOfflineAndChangeElsewhere()
        comeBack { app.reconnect() }
        type("typed since")

        answer()

        assertSentAndKept("typed since")
        assertEquals(1, additions())
    }

    @Test
    fun anEditSurvivesARestartWhileTheDeletionWaits() {
        deleteOfflineAndChangeElsewhere()
        comeBack { restart() }
        type("typed since")

        restart()
        answer()

        assertSentAndKept("typed since")
        assertEquals(1, additions())
    }

    @Test
    fun anEditSurvivesARestartBeforeItIsSentAgain() {
        deleteOfflineAndChangeElsewhere()
        comeBack { restart() }
        type("typed since")
        // What is sent after the confirmation doesn't arrive.
        server.holdsChanges = true
        answer()
        app.waitUntil("the edit is sent again") { server.requests.count { ":c:" in it } == 2 }

        app.kill()
        server.loseHeldChanges()
        restart()

        assertSentAndKept("typed since")
        assertEquals(1, additions())
    }

    @Test
    fun anEditStaysStoredWhenItCannotBeStoredAsQueuedAgain() {
        deleteOfflineAndChangeElsewhere()
        comeBack { restart() }
        type("typed since")
        isQueueFull = true
        server.holdsChanges = true
        answer()
        app.waitUntil("the edit is sent again") { server.requests.count { ":c:" in it } == 2 }

        app.kill()
        server.loseHeldChanges()
        isQueueFull = false
        restart()

        assertSentAndKept("typed since")
        assertEquals(1, additions())
    }

    @Test
    fun anEditIsSentWhenTheAnswerToTheDeletionIsLost() {
        deleteOfflineAndChangeElsewhere()
        comeBack { restart() }
        type("typed since")

        app.disconnect()
        server.await {
            server.holdsAnswers = false
            server.loseHeldAnswers()
        }
        app.reconnect()

        assertSentAndKept("typed since")
        assertEquals(1, additions())
    }

    @Test
    fun aLaterEditGoesAsAChangeToTheNoteSentAgain() {
        deleteOfflineAndChangeElsewhere()
        comeBack { restart() }
        type("typed since")
        answer()
        assertSentAndKept("typed since")
        server.requests.clear()

        type("typed later")

        assertSentAndKept("typed later")
        val sent = server.requests.single { ":c:" in it }
        assertTrue(sent, JSONObject(sent.substringAfter(":c:")).has("sv"))
    }

    /** The deletion is sent and applied, its answer is on the way, and the note has its row again. */
    private fun comeBack(connect: () -> Unit) {
        server.holdsAnswers = true
        connect()
        app.waitUntil("the note comes back") { serverContent() == null && rowExists() && !app.isWriting() }
    }

    private fun answer() = server.await {
        server.holdsAnswers = false
        server.sendHeldAnswers()
    }

    private fun type(text: String) {
        notes().getNewest(KEY).apply { content = text }.save()
        app.waitUntil("$text is stored") { storedText() == text && !app.isWriting() }
    }

    /** The server, this device after a restart, and a second device have [text]. */
    private fun assertSentAndKept(text: String) {
        app.waitUntil("the server has $text") {
            serverContent() == text && app.allWaitingChanges().isEmpty() && !app.isWriting()
        }
        restart()
        settle(Duration.ofSeconds(8))
        app.assertSyncedWith(ACCOUNT)
        assertEquals(text, storedText())
        assertEquals(text, serverContent())

        second?.kill()
        context.deleteDatabase("second-$DATABASE")
        second = SyncedApp(SecondDevice(context), server).apply {
            logIn(ACCOUNT)
            assertSyncedWith(ACCOUNT)
            assertEquals(text, content(KEY))
        }
    }

    // With no room, Simperium's queue only logs that it couldn't store a change.
    private fun fullQueue(queue: Channel.Serializer) = object : Channel.Serializer by queue {
        override fun onQueueChange(change: Change) {
            if (!isQueueFull) queue.onQueueChange(change)
        }
    }

    // What the server took as the note's first version, after the one that the two devices started with.
    private fun additions() = server.await {
        server.account(ACCOUNT).changesOf("note").count { it.getString("id") == KEY && it.optInt("ev") == 1 }
    } - 1

    private fun deleteOfflineAndChangeElsewhere() {
        server.await { server.change(server.account(ACCOUNT), "note", KEY, JSONObject().put("content", "synced")) }
        app = syncedApp()
        app.logIn(ACCOUNT)
        app.assertSyncedWith(ACCOUNT)
        // The download stores the note twice, and the second one can still be on its way. It would undo the deletion.
        app.waitUntil("the download is stored") { !app.isWriting() }
        app.disconnect()
        notes().getNewest(KEY).delete()
        app.waitUntil("the row is deleted") { !rowExists() && !app.isWriting() }
        server.await {
            val account = server.account(ACCOUNT)
            val data = JSONObject(account.entitiesOf("note").getValue(KEY).data.toString())
            server.change(account, "note", KEY, data.put("content", "changed elsewhere"))
        }
        server.requests.clear()
    }

    private fun restart() {
        app.kill()
        app = syncedApp()
        app.start()
    }

    private fun syncedApp() = SyncedApp(context, server, queueFault = ::fullQueue)

    @Suppress("UNCHECKED_CAST")
    private fun notes() = app.buckets.getValue("note") as Bucket<Note>

    private fun rowExists() = app.database
        .rawQuery("SELECT 1 FROM objects WHERE bucket = ? AND key = ?", arrayOf(notes().name, KEY))
        .use { it.moveToFirst() }

    private fun storedText(): String? = app.database
        .rawQuery("SELECT data FROM objects WHERE bucket = ? AND key = ?", arrayOf(notes().name, KEY))
        .use { if (it.moveToFirst()) JSONObject(it.getString(0)).getString("content") else null }

    private fun serverContent(): String? = server.await {
        server.account(ACCOUNT).entitiesOf("note")[KEY]?.data?.getString("content")
    }

    companion object {
        private const val ACCOUNT = "me"
        private const val KEY = "deleted"
        private const val DATABASE = "simperium-store"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty("org.bouncycastle.bks.enable_v1")
        }
    }
}

/** A second device, with its own database and preferences. */
internal class SecondDevice(context: Context) : ContextWrapper(context) {
    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
        super.getSharedPreferences("second-$name", mode)

    override fun openOrCreateDatabase(
        name: String?,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?,
    ): SQLiteDatabase = super.openOrCreateDatabase("second-$name", mode, factory)

    override fun openOrCreateDatabase(
        name: String?,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?,
        errorHandler: DatabaseErrorHandler?,
    ): SQLiteDatabase = super.openOrCreateDatabase("second-$name", mode, factory, errorHandler)
}
