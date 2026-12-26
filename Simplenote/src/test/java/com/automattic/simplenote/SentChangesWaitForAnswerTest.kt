package com.automattic.simplenote

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A change that is taken back before the server has answered it. Simperium then finds nothing to send on its retry,
 * five seconds after the first try, which the tests run at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SentChangesWaitForAnswerTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = FakeSimperiumServer()
    private var app = newApp()

    private enum class Order {
        SLOW_ANSWER,
        RETRY_BEFORE_DISCONNECT,
        RETRY_BEFORE_RECONNECT_IS_ANSWERED,
    }

    private class Field(val name: String, val before: Any, val after: Any)

    private val content = Field("content", "one", "one!")
    private val pin = Field("systemTags", JSONArray(), JSONArray().put("pinned"))
    private val tag = Field("tags", JSONArray(), JSONArray().put("tag"))

    @After
    fun tearDown() {
        app.kill()
        server.stop()
    }

    @Test
    fun aCharacterTypedAndDeletedDuringASlowAnswer() = assertTakenBack(content, Order.SLOW_ANSWER)

    @Test
    fun aCharacterTypedAndDeletedBeforeTheConnectionDrops() = assertTakenBack(content, Order.RETRY_BEFORE_DISCONNECT)

    @Test
    fun aCharacterTypedAndDeletedBeforeASlowReconnect() =
        assertTakenBack(content, Order.RETRY_BEFORE_RECONNECT_IS_ANSWERED)

    @Test
    fun aPinTakenBackDuringASlowAnswer() = assertTakenBack(pin, Order.SLOW_ANSWER)

    @Test
    fun aPinTakenBackBeforeTheConnectionDrops() = assertTakenBack(pin, Order.RETRY_BEFORE_DISCONNECT)

    @Test
    fun aPinTakenBackBeforeASlowReconnect() = assertTakenBack(pin, Order.RETRY_BEFORE_RECONNECT_IS_ANSWERED)

    @Test
    fun aTagTakenBackDuringASlowAnswer() = assertTakenBack(tag, Order.SLOW_ANSWER)

    @Test
    fun aTagTakenBackBeforeTheConnectionDrops() = assertTakenBack(tag, Order.RETRY_BEFORE_DISCONNECT)

    @Test
    fun aTagTakenBackBeforeASlowReconnect() = assertTakenBack(tag, Order.RETRY_BEFORE_RECONNECT_IS_ANSWERED)

    @Test
    fun aChangeThatTheServerNeverGotDoesNotHoldBackTheNext() {
        sendAndTakeBack(isLost = true)
        retry()

        app.disconnect()
        loseTheChange()
        app.reconnect()

        assertNextChangeIsSent()
    }

    @Test
    fun aRetryAfterTheReconnectThatNeverGotToTheServerDoesNotHoldBackTheNext() {
        sendAndTakeBack(isLost = true)
        app.disconnect()
        loseTheChange()
        app.reconnect()
        app.waitUntil("the channel has started again") { server.socket.buckets.size == app.buckets.size }
        server.await { Thread.sleep(SETTLE_MILLIS) }

        retry()

        assertNextChangeIsSent()
    }

    // The server no longer knows where the app was, and it downloads everything, which names no changes.
    @Test
    fun aChangeThatTheServerNeverGotDoesNotHoldBackTheNextAfterAFullDownload() {
        sendAndTakeBack(isLost = true)
        retry()

        app.disconnect()
        loseTheChange()
        app.execSql("UPDATE changeVersions SET changeVersion = 'forgotten'")
        app.reconnect()

        assertNextChangeIsSent()
    }

    @Test
    fun theChangeStillWaitsForItsAnswerAfterTheProcessEnded() {
        sendAndTakeBack()
        retry()

        app.kill()
        server.holdsAnswers = false
        app = newApp()
        app.start()

        assertSynced(content.before, versions = 3)
    }

    @Test
    fun aChangeThatTheServerNeverGotDoesNotHoldBackTheNextAfterTheProcessEnded() {
        sendAndTakeBack(isLost = true)
        retry()

        app.kill()
        loseTheChange()
        app = newApp()
        app.start()

        assertNextChangeIsSent()
    }

    private fun assertTakenBack(field: Field, order: Order) {
        sendAndTakeBack(field)

        when (order) {
            Order.SLOW_ANSWER -> {
                retry()
                server.holdsAnswers = false
                server.await { server.sendHeldAnswers() }
            }

            Order.RETRY_BEFORE_DISCONNECT -> {
                retry()
                app.disconnect()
                server.holdsAnswers = false
                app.reconnect()
            }

            Order.RETRY_BEFORE_RECONNECT_IS_ANSWERED -> {
                app.disconnect()
                server.holdsAnswers = false
                server.holdsReplies = true
                app.reconnect()
                app.waitUntil("the channel has started again") { server.socket.buckets.size == app.buckets.size }
                retry()
                server.releaseReplies(0)
            }
        }

        assertSynced(field.before, versions = 3, field.name)
    }

    /** Changes [field] of a synced note, and takes that back while the server's answer is still to come. */
    private fun sendAndTakeBack(field: Field = content, isLost: Boolean = false) {
        app.logIn(ACCOUNT)
        app.waitUntil("the account is downloaded") { notes().hasChangeVersion() }
        val note = notes().newObject(KEY)
        note.setProperty("content", "one")
        note.setProperty("systemTags", JSONArray())
        note.setProperty("tags", JSONArray())
        note.save()
        app.waitUntil("the server has the note") { onServer("content") == "one" && app.allWaitingChanges().isEmpty() }

        if (isLost) server.holdsChanges = true else server.holdsAnswers = true
        set(field.name, field.after)
        app.waitUntil("the change is sent") {
            app.sentChanges("note").containsKey(KEY) && (isLost || versions() == 2)
        }
        if (isLost) server.await { }
        set(field.name, field.before)
        app.waitUntil("the second change waits its turn") { app.queuedChanges("note").isNotEmpty() }
    }

    private fun loseTheChange() {
        server.loseHeldChanges()
        server.holdsChanges = false
    }

    // And what Simperium does with it, before anything else happens.
    private fun retry() {
        app.sentChanges("note").getValue(KEY).timer.run()
        app.waitUntil("the retry is dealt with") { app.receivedChanges("note").isEmpty() }
        app.awaitSleep("note")
    }

    private fun assertNextChangeIsSent() {
        set("content", "three")
        assertSynced("three", versions = 2)
    }

    private fun assertSynced(value: Any, versions: Int, name: String = "content") {
        runCatching {
            app.waitUntil("nothing waits") { app.allWaitingChanges().isEmpty() && this.versions() == versions }
        }
        assertEquals("on the server", value.toString(), onServer(name))
        assertEquals("here", value.toString(), notes().get(KEY).getProperty(name).toString())
        assertEquals("versions", versions, this.versions())
        assertEquals("waiting", 0, app.allWaitingChanges().size)
        assertEquals("stored", emptySet<String>() to emptySet<String>(), app.storedChanges("note"))
    }

    private fun set(name: String, value: Any) = notes().get(KEY).run {
        setProperty(name, value)
        save()
    }

    @Suppress("UNCHECKED_CAST")
    private fun notes() = app.buckets.getValue("note") as Bucket<Note>

    private fun entity() = server.account(ACCOUNT).entitiesOf("note")[KEY]

    private fun onServer(name: String): String? = server.await { entity()?.data?.opt(name)?.toString() }

    private fun versions(): Int = server.await { entity()?.version ?: 0 }

    private fun newApp() = SyncedApp(context, server)

    companion object {
        private const val ACCOUNT = "me"
        private const val KEY = "a-note"
        private const val SETTLE_MILLIS = 300L

        @BeforeClass
        @JvmStatic
        fun setUp() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }
    }
}
