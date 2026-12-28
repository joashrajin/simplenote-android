package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
    fun aChangeThatWasLostOnAConnectionThatStaysIsSentAgain() {
        sendAndTakeBack(isLost = true)
        retry()
        loseTheChange()

        app.resendUnanswered()

        assertSynced("one", versions = 3)
        assertNextChangeIsSent(versions = 4)
    }

    @Test
    fun aChangeThatTheServerNeverGotIsSentAgainOnTheNextConnection() {
        sendAndTakeBack(isLost = true)
        retry()
        app.disconnect()
        loseTheChange()
        app.reconnect()
        waitUntilStarted()

        app.resendUnanswered()

        assertSynced("one", versions = 3)
        assertNextChangeIsSent(versions = 4)
    }

    // The one test that waits for the timer.
    @Test
    fun aChangeThatTheServerNeverGotIsSentAgainByItself() {
        sendAndTakeBack(isLost = true)
        retry()

        loseTheChange()

        assertSynced("one", versions = 3)
    }

    @Test
    fun anotherDevicesChangeBeforeTheReconnectIsAnsweredDoesNotDropTheTakeBack() {
        sendAndTakeBack()
        retry()
        app.disconnect()
        server.holdsAnswers = false
        server.holdsReplies = true
        app.reconnect()
        waitUntilStarted()
        val other = server.await {
            server.change(server.account(ACCOUNT), "note", "other-note", JSONObject().put("content", "theirs"))
        }
        server.await { server.socket.receive("note", "c:" + JSONArray().put(other)) }
        app.resendUnanswered()
        server.releaseReplies(0)

        assertSynced("one", versions = 3)
    }

    // The server would merge the old change into the other device's.
    @Test
    fun aChangeIsNotSentAgainOnceAnotherDevicesHasArrived() {
        server.transformsOldChanges = true
        sendAndTakeBack(isLost = true)
        retry()
        app.resendUnanswered()
        loseTheChange()
        changeElsewhere("theirs")
        app.waitUntil("the other device's change has arrived") { content() == "theirs" }

        repeat(WAITS) { app.resendUnanswered() }

        assertSynced("theirs", versions = 2)
    }

    @Test
    fun aTakeBackSurvivesAnotherDevicesChangeThatOvertakesTheFirstFoundByTheRetry() {
        server.transformsOldChanges = true
        sendAndTakeBack(isLost = true)
        changeElsewhere("their one")
        app.waitUntil("the other device's change has arrived") { content() == "their one" }
        retry()

        server.sendHeldChanges()

        assertSynced("their one", versions = 4)
    }

    @Test
    fun aTakeBackSurvivesAnotherDevicesChangeThatOvertakesTheFirstFoundByAResend() {
        server.transformsOldChanges = true
        sendAndTakeBack(isLost = true)
        retry()
        changeElsewhere("their one")
        app.waitUntil("the other device's change has arrived") { content() == "their one" }
        app.resendUnanswered()

        server.sendHeldChanges()

        assertSynced("their one", versions = 4)
    }

    // The merge queues the edit again, after the ghost has moved. The take-back then takes its place.
    @Test
    fun aTakeBackMadeAfterAnotherDevicesChangeWasMergedSurvivesTheFirstOnItsWay() {
        server.transformsOldChanges = true
        send(isLost = true)
        changeElsewhere("their one")
        app.waitUntil("the edit is merged and waits its turn") {
            content() == "their one!" && app.queuedChanges("note").isNotEmpty()
        }
        val merged = app.queuedChanges("note").single().changeId
        set("content", "their one")
        app.waitUntil("the take-back takes its place") {
            app.queuedChanges("note").singleOrNull()?.changeId.let { it != null && it != merged }
        }
        retry()

        server.sendHeldChanges()

        assertSynced("their one", versions = 4)
    }

    // Its place in Simperium's queue waits for the lock that the change thread has while it applies the server's.
    @Test
    fun aTakeBackStoredBeforeAnotherDevicesChangeAndQueuedAfterItSurvives() {
        server.transformsOldChanges = true
        send(isLost = true)
        val (isApplying, goOn) = holdTheChangeThreadAt("another-note")
        // Both in one message, so that they are applied in one go.
        server.await {
            val data = JSONObject(entity()!!.data.toString())
            val another = server.change(server.account(ACCOUNT), "note", "another-note", data)
            server.socket.receive("note", "c:${JSONArray(listOf(another, writeElsewhere("their one")))}")
        }
        assertTrue("the changes are being applied", isApplying.await(10, TimeUnit.SECONDS))
        set("content", "one")
        app.waitUntil("the take-back is stored") { storedData().getString("content") == "one" }
        goOn.countDown()
        app.waitUntil("the take-back is queued after the other change") {
            content() == "their one" && app.queuedChanges("note").isNotEmpty()
        }
        retry()

        server.sendHeldChanges()

        assertSynced("their one", versions = 4)
    }

    @Test
    fun aTakeBackSurvivesTheRetryOfTheFirstWhileItWaitsToBeQueued() {
        server.transformsOldChanges = true
        send(isLost = true)
        val (isApplying, goOn) = holdTheChangeThreadAt("another-note")
        server.await {
            val data = JSONObject(entity()!!.data.toString())
            val theirs = writeElsewhere("their one")
            val another = server.change(server.account(ACCOUNT), "note", "another-note", data)
            server.socket.receive("note", "c:${JSONArray(listOf(theirs, another))}")
        }
        assertTrue("the changes are being applied", isApplying.await(10, TimeUnit.SECONDS))
        set("content", "their one")
        app.waitUntil("the take-back is stored") { storedData().getString("content") == "their one" }
        app.sentChanges("note").getValue(KEY).timer.run()
        goOn.countDown()
        app.waitUntil("the other device's changes are applied") { app.receivedChanges("note").isEmpty() }
        app.awaitSleep("note")
        // The take-back is queued, now that the lock is free.
        server.await { Thread.sleep(SETTLE_MILLIS) }

        server.sendHeldChanges()

        assertSynced("their one", versions = 4)
    }

    @Test
    fun anEditMadeWhileAnOvertakenChangeWaitsGoesOutWhenItIsGivenUp() {
        sendAndTakeBack(isLost = true)
        loseTheChange()
        changeElsewhere("theirs")
        app.waitUntil("the other device's change has arrived") { content() == "theirs" }
        retry()

        set("content", "three")
        // Fewer than it takes: the app's own timer may have added one.
        repeat(WAITS - 2) { app.resendUnanswered() }
        assertEquals("still waiting", 2, versions())
        assertTrue("still waiting", app.queuedChanges("note").isNotEmpty())
        repeat(2) { app.resendUnanswered() }

        assertSynced("three", versions = 3)
    }

    @Test
    fun aSyncedCopyTooLongToReadDoesNotEndTheAppWhileAChangeWaits() {
        sendAndTakeBack(isLost = true)
        retry()
        loseTheChange()
        app.execSql(
            "UPDATE ghosts SET version = version + 1, payload = hex(zeroblob(2000000)) WHERE simperiumKey = '$KEY'"
        )

        app.resendUnanswered()
    }

    // The server has moved on, and the app hasn't heard of it.
    @Test
    fun aResendThatTheServerRefusesAsOutdatedLeavesTheOtherDevicesChange() {
        sendAndTakeBack(isLost = true)
        retry()
        loseTheChange()
        val other = server.await { writeElsewhere("theirs") }

        app.resendUnanswered()
        app.waitUntil("the refusal is dealt with") { app.allWaitingChanges().isEmpty() }
        // Nothing else would wake the thread for a message that it sleeps through.
        app.awaitChangeThread("note")
        server.await { server.socket.receive("note", "c:" + JSONArray().put(other)) }

        assertSynced("theirs", versions = 2)
    }

    @Test
    fun aLogoutEndsTheResending() {
        sendAndTakeBack(isLost = true)
        retry()

        app.logOut()
        loseTheChange()
        app.logIn("other")
        app.waitUntil("the other account is downloaded") { notes().hasChangeVersion() }
        app.resendUnanswered()
        server.await { }

        assertEquals("on the server", "one", onServer("content"))
        assertEquals("versions", 1, versions())
        assertEquals("the other account", emptySet<String>(), server.await {
            server.account("other").entitiesOf("note").keys.toSet()
        })
    }

    @Test
    fun aDeleteThatWasLostIsSentAgain() {
        sendDelete()
        retry()
        loseTheChange()

        app.resendUnanswered()

        assertDeleted()
    }

    // The process no longer has a copy of the note, which is all the retry looks for.
    @Test
    fun aDeleteThatWasLostIsSentAgainAfterTheProcessEnded() {
        sendDelete()

        app.kill()
        loseTheChange()
        app = newApp()
        app.start()
        waitUntilStarted()
        retry()
        app.resendUnanswered()

        assertDeleted()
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

    // What it was can't be told from what is stored, so it isn't sent again.
    @Test
    fun afterTheProcessEndedAChangeThatTheServerNeverGotIsGivenUpAfterAMinute() {
        sendAndTakeBack(isLost = true)

        app.kill()
        loseTheChange()
        app = newApp()
        app.start()
        waitUntilStarted()
        retry()
        repeat(11) { app.resendUnanswered() }
        assertEquals("still waits", 2, app.allWaitingChanges().size)
        app.resendUnanswered()

        app.waitUntil("nothing waits") { app.allWaitingChanges().isEmpty() }
        assertNextChangeIsSent(versions = 2)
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
        send(field, isLost)
        set(field.name, field.before)
        app.waitUntil("the second change waits its turn") { app.queuedChanges("note").isNotEmpty() }
    }

    private fun send(field: Field = content, isLost: Boolean = false) {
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
    }

    /**
     * Holds the change thread when it comes to store the ghost of [key], until the second latch is counted down.
     * Applying the server's changes, it has the lock that queueing one takes. The first latch tells that it is there.
     */
    private fun holdTheChangeThreadAt(key: String): Pair<CountDownLatch, CountDownLatch> {
        val isHeld = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val ghosts = ReflectionHelpers.getField<GhostStorageProvider>(notes(), "mGhostStore")
        ReflectionHelpers.setField(notes(), "mGhostStore", object : GhostStorageProvider by ghosts {
            override fun saveGhost(bucket: Bucket<*>?, ghost: Ghost?) {
                if (ghost?.simperiumKey == key) {
                    isHeld.countDown()
                    goOn.await(10, TimeUnit.SECONDS)
                }
                ghosts.saveGhost(bucket, ghost)
            }
        })

        return isHeld to goOn
    }

    private fun sendDelete() {
        app.logIn(ACCOUNT)
        app.waitUntil("the account is downloaded") { notes().hasChangeVersion() }
        val note = notes().newObject(KEY)
        note.setProperty("content", "one")
        note.save()
        app.waitUntil("the server has the note") { onServer("content") == "one" && app.allWaitingChanges().isEmpty() }
        server.holdsChanges = true
        notes().get(KEY).delete()
        app.waitUntil("the delete is sent") { app.sentChanges("note").containsKey(KEY) }
        server.await { }
    }

    private fun assertDeleted() {
        app.waitUntil("nothing waits") { app.allWaitingChanges().isEmpty() }
        assertEquals("on the server", null, server.await { entity() })
        assertEquals("stored", emptySet<String>() to emptySet<String>(), app.storedChanges("note"))
    }

    private fun waitUntilStarted() {
        app.waitUntil("the channel has started") {
            app.channel("note").let { it.isStarted && it.isConnected } && server.socket.buckets.containsValue("note")
        }
        server.await { Thread.sleep(SETTLE_MILLIS) }
    }

    private fun changeElsewhere(text: String) = server.await {
        server.socket.push(server.account(ACCOUNT), "note", writeElsewhere(text))
    }

    // On the server's thread.
    private fun writeElsewhere(text: String): JSONObject {
        val data = JSONObject(entity()!!.data.toString()).put("content", text)

        return server.change(server.account(ACCOUNT), "note", KEY, data)
    }

    private fun storedData(): JSONObject {
        val client = ReflectionHelpers.getField<Any>(app, "client")
        val database = ReflectionHelpers.getField<SQLiteDatabase>(client, "mDatabase")

        return database.rawQuery("SELECT data FROM objects WHERE key = '$KEY'", null).use {
            it.moveToFirst()
            JSONObject(it.getString(0))
        }
    }

    private fun content() = notes().get(KEY).getProperty("content")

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

    private fun assertNextChangeIsSent(versions: Int) {
        set("content", "three")
        assertSynced("three", versions)
    }

    private fun assertSynced(value: Any, versions: Int, name: String = "content") {
        runCatching {
            app.waitUntil("it is synced") {
                app.allWaitingChanges().isEmpty() && this.versions() == versions &&
                    notes().get(KEY).getProperty(name).toString() == value.toString()
            }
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
        private const val WAITS = 12

        @BeforeClass
        @JvmStatic
        fun setUp() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }
    }
}
