package com.automattic.simplenote

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** While a bucket's notes are downloaded again, its changes wait for the end of the download. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChangesDuringDownloadTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = FakeSimperiumServer()
    private val app by lazy { SyncedApp(context, server) }

    @After
    fun close() {
        app.kill()
        server.stop()
    }

    @Test
    fun aSaveDuringTheDownloadDoesNotSendWhatWaits() {
        startDownloadWithAnEditThatWaits()

        app.create("new")
        app.awaitTakenUp("new")

        assertEquals(emptyList<String>(), sentToServer())
        server.sendHeldEntities()
        app.awaitAgreement()
        assertEquals(TYPED, app.text(EDITED))
    }

    @Test
    fun aPushDuringTheDownloadDoesNotSendWhatWaits() {
        startDownloadWithAnEditThatWaits()

        server.push(server.account(ACCOUNT), "note", addElsewhere("added-elsewhere"))
        app.awaitTakenUp(EDITED)

        assertEquals(emptyList<String>(), sentToServer())
        server.sendHeldEntities()
        app.awaitAgreement()
        assertEquals(TYPED, app.text(EDITED))
    }

    @Test
    fun whatWaitsIsSentOnceTheDownloadHasBeenSilentForAMinute() {
        startDownloadWithAnEditThatWaits()

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(59))
        app.create("early")
        app.awaitTakenUp("early")
        assertEquals(emptyList<String>(), sentToServer())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        app.create("late")

        app.waitUntil("every change is sent") {
            server.await { listOf("early", "late", EDITED).all { it in server.account(ACCOUNT).entitiesOf("note") } } &&
                serverText(EDITED) == TYPED
        }
    }

    @Test
    fun whatWaitsIsSentAfterADownloadThatWasInterrupted() {
        startDownloadWithAnEditThatWaits()
        app.create("new")
        app.awaitTakenUp("new")
        app.disconnect()
        // To the connection that is gone.
        server.sendHeldEntities()

        app.reconnect()

        app.awaitAgreement()
        assertEquals(TYPED, app.text(EDITED))
    }

    /**
     * One note has another device's change, so its download is the first that the server is asked for. The one behind it
     * in the index has an edit that was only made here.
     */
    private fun startDownloadWithAnEditThatWaits() {
        val keys = listOf(CHANGED, EDITED, OTHER)
        keys.forEach { addElsewhere(it) }
        app.logIn(ACCOUNT)
        app.waitUntil("the notes are downloaded") {
            app.channel("note").haveCompleteIndex() && keys.all { app.content(it) != null }
        }
        app.awaitSleep("note")
        app.disconnect()
        app.notes.get(EDITED).apply { content = TYPED }.save()
        app.waitUntil("the edit is stored and queued") {
            app.content(EDITED) == TYPED && app.queuedChanges("note").any { it.key == EDITED }
        }
        editElsewhere("changed elsewhere", CHANGED)
        server.holdsEntities = true
        server.requests.clear()
        app.notes.setChangeVersion("too-old")
        app.reconnect()
        app.waitUntil("a note is asked for") { server.requests.any { it.endsWith(":e:$CHANGED.2") } }
    }

    private fun sentToServer() = server.await { server.requests.filter { ":c:{" in it } }

    private fun SyncedApp.awaitTakenUp(key: String) = waitUntil("the change of $key is taken up") {
        // On its way, or already at the server.
        val isTakenUp = key in sentChanges("note") || sentToServer().any { "\"$key\"" in it }
        isTakenUp && queuedChanges("note").isEmpty()
    }

    private val SyncedApp.notes: Bucket<Note>
        @Suppress("UNCHECKED_CAST")
        get() = buckets.getValue("note") as Bucket<Note>

    private fun SyncedApp.text(key: String): String = notes.get(key).content

    private fun SyncedApp.awaitAgreement() = waitUntil("the app and the server agree") {
        val (latest, onServer) = server.await {
            val account = server.account(ACCOUNT)
            account.changeVersion("note") to
                account.entitiesOf("note").mapValues { it.value.data.getString("content") }
        }
        val onDevice = notes.allObjects().use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.simperiumKey, cursor.getObject().content) }
        }
        notes.changeVersion == latest && !isWriting() && queuedChanges("note").isEmpty() &&
            sentChanges("note").isEmpty() && onServer == onDevice
    }

    private fun addElsewhere(key: String) = server.await {
        val data = JSONObject()
            .put("content", "line one")
            .put("tags", JSONArray())
            .put("systemTags", JSONArray())
            .put("deleted", false)
            .put("shareURL", "")
            .put("publishURL", "")
            .put("creationDate", 1_700_000_000)
            .put("modificationDate", 1_700_000_000)
        server.change(server.account(ACCOUNT), "note", key, data)
    }

    private fun serverText(key: String): String =
        server.await { server.account(ACCOUNT).entitiesOf("note").getValue(key).data.getString("content") }

    private fun editElsewhere(content: String, key: String) = server.await {
        val old = server.account(ACCOUNT).entitiesOf("note").getValue(key).data
        server.change(server.account(ACCOUNT), "note", key, JSONObject(old.toString()).put("content", content))
    }

    companion object {
        private const val ACCOUNT = "me"
        private const val CHANGED = "changed-elsewhere"
        private const val EDITED = "edited-here"
        private const val OTHER = "other"
        private const val TYPED = "typed here"
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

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
