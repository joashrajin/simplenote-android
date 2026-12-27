package com.automattic.simplenote

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.simperium.client.Change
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
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * A change thread of Simperium that is given something just as it goes to sleep sleeps through it. The next heartbeat
 * reply wakes it, once the server has told its channel what it missed. Over Simperium's own client, sockets, channels
 * and database, with a fake server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HeartbeatWakeTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val crashes = CopyOnWriteArrayList<Throwable>()
    private var defaultCrashHandler: Thread.UncaughtExceptionHandler? = null
    private val server = FakeSimperiumServer()
    private val apps = ArrayList<SyncedApp>()
    private val gaps = ArrayList<Gap>()

    init {
        defaultCrashHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, crash ->
            // A thread left from an earlier test can find that test's pool stopped.
            if (crash !is RejectedExecutionException) {
                crashes.add(crash)
            }
        }
    }

    @After
    fun stopThreads() {
        gaps.forEach { it.release() }
        // Stopping the threads makes more.
        val crashesInTest = crashes.toList()
        apps.forEach { it.kill() }
        server.stop()
        Thread.setDefaultUncaughtExceptionHandler(defaultCrashHandler)
        assertEquals(emptyList<Throwable>(), crashesInTest)
    }

    @Test
    fun aSaveThatTheThreadSleptThroughIsSentAtTheNextHeartbeat() {
        val app = syncedApp()
        val sentBefore = sentCount()
        val gaps = app.holdThreadsBeforeTheirSleep()

        app.write(KEY, "typed")
        RobolectricTestSync.awaitQuiet()
        gaps.release()
        RobolectricTestSync.awaitQuiet()
        assertEquals("slept through", sentBefore, sentCount())

        app.assertEachSentOnce(ACCOUNT) { heartbeat() }
    }

    @Test
    fun aChangeFromElsewhereThatTheThreadSleptThroughIsStoredAtTheNextHeartbeat() {
        val app = syncedApp()
        val gaps = app.holdThreadsBeforeTheirSleep()

        changeElsewhere(app, KEY, "theirs")
        RobolectricTestSync.awaitQuiet()
        gaps.release()
        RobolectricTestSync.awaitQuiet()
        assertEquals("slept through", null, app.content(KEY))

        heartbeat()

        app.assertSyncedWith(ACCOUNT)
    }

    @Test
    fun anAnswerThatTheThreadSleptThroughIsTakenUpAtTheNextHeartbeatAndNothingIsSentAgain() {
        val app = syncedApp()
        val sentBefore = sentCount()
        server.holdsAnswers = true
        app.write(KEY, "typed")
        app.waitUntil("every bucket has sent") { sentCount() == sentBefore + app.buckets.size }
        val gaps = app.holdThreadsBeforeTheirSleep()

        server.holdsAnswers = false
        server.await { server.sendHeldAnswers() }
        RobolectricTestSync.awaitQuiet()
        gaps.release()
        RobolectricTestSync.awaitQuiet()
        assertEquals("slept through", app.buckets.size, app.allWaitingChanges().size)

        heartbeat()

        app.waitUntil("every answer is taken up") { app.allWaitingChanges().isEmpty() }
        assertEquals("not sent again", sentBefore + app.buckets.size, sentCount())
    }

    // Its loop ends without an index, and starting it does nothing while that thread is not over yet.
    @Test
    fun aSaveThatFoundTheThreadStillEndingIsSentAtTheNextHeartbeat() {
        val app = syncedApp()
        val sentBefore = sentCount()
        app.buckets.keys.forEach { app.replaceThreadWithOneThatIsEnding(it) }

        app.write(KEY, "typed")
        RobolectricTestSync.awaitQuiet()
        assertEquals("nothing took them up", sentBefore, sentCount())

        app.assertEachSentOnce(ACCOUNT) { heartbeat() }
    }

    @Test
    fun aHeartbeatBeforeTheServerSaysWhatWasMissedSendsNothing() {
        val app = syncedApp()
        app.disconnect()
        app.write(KEY, "typed")
        changeElsewhere(app, OTHER_KEY, "theirs")
        val sentBefore = sentCount()
        val socketCount = server.socketCount
        server.holdsReplies = true
        app.reconnect()
        app.awaitStart(socketCount)

        heartbeat()
        RobolectricTestSync.awaitQuiet()

        assertEquals("nothing is sent yet", sentBefore, sentCount())
        app.assertEachSentOnce(ACCOUNT) { server.releaseReplies(pauseMillis = 5) }
    }

    @Test
    fun aHeartbeatDuringTheDownloadOfALaterLoginSendsNothing() {
        val app = syncedApp()
        server.await {
            app.buckets.keys.forEach { server.change(server.account(OTHER_ACCOUNT), it, OTHER_KEY, data("theirs")) }
        }
        app.logOut()
        val socketCount = server.socketCount
        server.holdsReplies = true
        app.logIn(OTHER_ACCOUNT)
        app.awaitStart(socketCount, OTHER_ACCOUNT)
        // Each channel's login and the list of what it has, and none of the entities it then asks for.
        var released = 0
        server.releaseReplies(pauseMillis = 5) { ++released == 2 * app.buckets.size }
        app.waitUntil("every channel has asked for what is in its list") {
            server.requests.count { it.contains(":e:$OTHER_KEY.") } == app.buckets.size
        }
        RobolectricTestSync.awaitQuiet()
        val sentBefore = sentCount()
        // A save that nothing but a wake would take up before the download is over.
        val gaps = app.holdThreadsBeforeTheirSleep()
        app.write(KEY, "typed")
        RobolectricTestSync.awaitQuiet()
        gaps.release()
        RobolectricTestSync.awaitQuiet()

        heartbeat()
        RobolectricTestSync.awaitQuiet()

        assertEquals("nothing is sent yet", sentBefore, sentCount())
        assertEquals("still queued", app.buckets.size, app.buckets.keys.sumOf { app.queuedChanges(it).size })
        app.assertEachSentOnce(OTHER_ACCOUNT) { server.releaseReplies(pauseMillis = 5) }
    }

    @Test
    fun aHeartbeatAfterALogoutSendsNothing() {
        val app = syncedApp()
        app.disconnect()
        app.write(KEY, "typed")
        val socketCount = server.socketCount
        app.reconnect()
        app.awaitStart(socketCount)
        app.assertSyncedWith(ACCOUNT)
        app.logOut()
        RobolectricTestSync.awaitQuiet()
        val requestsBefore = server.requests.toList()

        heartbeat()
        RobolectricTestSync.awaitQuiet()

        assertEquals(requestsBefore, server.requests.toList())
    }

    private fun syncedApp() = SyncedApp(context, server).also {
        apps.add(it)
        it.logIn(ACCOUNT)
        it.assertSyncedWith(ACCOUNT)
        RobolectricTestSync.awaitQuiet()
    }

    // A thread can sleep through an answer too, and Simperium then sends the change again. So the answers are kept until
    // every thread sleeps. Not until every bucket has sent: one held back for the download goes five seconds later.
    private fun SyncedApp.assertEachSentOnce(account: String, send: () -> Unit) {
        val sentBefore = sentCount()
        server.holdsAnswers = true
        send()
        waitUntil("every change is answered") {
            val sent = sentCount()
            if (areChangeThreadsAsleep()) server.await { if (sentCount() == sent) server.sendHeldAnswers() }
            sent >= sentBefore + buckets.size && allWaitingChanges().isEmpty()
        }
        server.holdsAnswers = false
        assertSyncedWith(account)
        assertEquals("each sent once", sentBefore + buckets.size, sentCount())
    }

    private fun SyncedApp.areChangeThreadsAsleep() = buckets.keys.all {
        ReflectionHelpers.getField<Thread?>(processor(this, it), "mThread")?.isAsleepInChangeProcessor() == true
    }

    private fun SyncedApp.awaitStart(earlierSockets: Int, account: String = ACCOUNT) =
        waitUntil("every channel has started") {
            server.await {
                server.socketCount > earlierSockets && server.socket.buckets.size == buckets.size &&
                    server.socket.account === server.account(account)
            }
        }

    // Over the latest connection, as the reply to the client's heartbeat.
    private fun heartbeat() = server.await { server.socket.receive("h:1") }

    /** How many changes the client has sent. */
    private fun sentCount() = server.requests.count { it.substringAfter(':').startsWith("c:") }

    private fun data(content: String) = JSONObject().put("content", content)

    /** Another device stores [content] under [key] in every bucket, and a connected client hears of it. */
    private fun changeElsewhere(app: SyncedApp, key: String, content: String) = app.buckets.keys.forEach { bucket ->
        val account = server.await { server.account(ACCOUNT) }
        server.push(account, bucket, server.await { server.change(account, bucket, key, data(content)) })
    }

    private fun processor(app: SyncedApp, bucket: String): Any =
        ReflectionHelpers.getField(app.channel(bucket), "mChangeProcessor")

    /** Wakes every bucket's thread, and holds it between its look for changes and its sleep. */
    private fun SyncedApp.holdThreadsBeforeTheirSleep(): List<Gap> = buckets.keys.map { bucket ->
        val processor = processor(this, bucket)
        val gap = Gap(ReflectionHelpers.getField(processor, "mPendingChanges"))
        gaps.add(gap)
        ReflectionHelpers.setField(processor, "mPendingChanges", gap)
        ReflectionHelpers.callInstanceMethod<Unit>(processor, "start")
        gap.awaitThread()
        gap
    }

    private fun List<Gap>.release() = forEach { it.release() }

    private fun SyncedApp.replaceThreadWithOneThatIsEnding(bucket: String) {
        val processor = processor(this, bucket)
        ReflectionHelpers.getField<Thread>(processor, "mThread").apply {
            interrupt()
            join(5_000)
        }
        // Not over for the first one that asks, which is the save.
        val ending = object : Thread() {
            private var isAsked = false

            override fun getState(): State = if (isAsked) State.TERMINATED else State.RUNNABLE.also { isAsked = true }
        }
        ReflectionHelpers.setField(processor, "mThread", ending)
    }

    /** The loop asks this map whether it is empty between its look for changes and its sleep. */
    private class Gap(private val changes: MutableMap<String, Change>) : MutableMap<String, Change> by changes {
        private val reached = CountDownLatch(1)
        private val released = CountDownLatch(1)

        @Volatile
        private var isHolding = true

        override fun isEmpty(): Boolean {
            val isEmpty = changes.isEmpty()

            if (isHolding) {
                isHolding = false
                reached.countDown()
                released.await()
            }

            return isEmpty
        }

        fun awaitThread() = assertTrue("The thread didn't get there", reached.await(5, TimeUnit.SECONDS))

        fun release() {
            isHolding = false
            released.countDown()
        }
    }

    companion object {
        private const val ACCOUNT = "owner"
        private const val OTHER_ACCOUNT = "other"
        private const val KEY = "typed"
        private const val OTHER_KEY = "theirs"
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
