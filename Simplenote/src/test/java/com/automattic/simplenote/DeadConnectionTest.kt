package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.simperium.android.WebSocketManager
import com.simperium.android.WebSocketManager.Connection
import com.simperium.android.WebSocketManager.ConnectionListener
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.util.ReflectionHelpers
import java.io.IOException
import java.time.Duration
import java.util.Timer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeoutException
import kotlin.concurrent.schedule

/**
 * A connection can be gone without the socket saying so, and a connect can fail in a way that Simperium does not try
 * again. Over Simperium's own client, sockets, channels and database, with a fake server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@Suppress("DEPRECATION") // Robolectric's connectivity is set up through NetworkInfo.
class DeadConnectionTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val crashes = CopyOnWriteArrayList<Throwable>()
    private var defaultCrashHandler: Thread.UncaughtExceptionHandler? = null
    private val server = FakeSimperiumServer()
    private val apps = ArrayList<SyncedApp>()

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
        // Stopping the threads makes more.
        val crashesInTest = crashes.toList()
        apps.forEach { it.kill() }
        server.stop()
        Thread.setDefaultUncaughtExceptionHandler(defaultCrashHandler)
        assertEquals(emptyList<Throwable>(), crashesInTest)
    }

    @Test
    fun aSocketThatStopsAnsweringIsReplaced() {
        val app = syncedApp()
        val dead = server.socket
        dead.die()

        app.sendHeartbeat()
        pass(seconds = 9)
        assertEquals("still waiting for the answer", 1, server.socketCount)
        pass(seconds = 2)

        app.awaitChannels(sockets = 2)
        assertTrue("the dead socket is closed", dead.isClosed)
    }

    @Test
    fun anEditSentIntoADeadSocketReachesTheServerOnceAfterTheReconnect() {
        val app = syncedApp()
        val sentBefore = sentCount()
        server.socket.die()
        app.write(KEY, "typed")
        RobolectricTestSync.awaitQuiet()

        app.sendHeartbeat()
        pass(seconds = 11)

        app.awaitChannels(sockets = 2)
        app.assertSyncedWith(ACCOUNT)
        RobolectricTestSync.awaitQuiet()
        assertEquals("each sent once", sentBefore + app.buckets.size, sentCount())
        app.assertEachAppliedOnce()
    }

    @Test
    fun anEditWhoseAnswerWasLostWithTheSocketIsNotSentAgain() {
        val app = syncedApp()
        val sentBefore = sentCount()
        server.holdsAnswers = true
        app.write(KEY, "typed")
        app.waitUntil("every bucket has sent") { sentCount() == sentBefore + app.buckets.size }
        server.socket.die()
        server.holdsAnswers = false
        server.await { server.sendHeldAnswers() }

        app.sendHeartbeat()
        pass(seconds = 11)

        app.awaitChannels(sockets = 2)
        app.assertSyncedWith(ACCOUNT)
        RobolectricTestSync.awaitQuiet()
        assertEquals("not sent again", sentBefore + app.buckets.size, sentCount())
        app.assertEachAppliedOnce()
    }

    @Test
    fun anAnsweredHeartbeatNeverReplacesTheSocket() {
        val app = syncedApp()
        server.answersHeartbeats = true

        repeat(5) {
            app.sendHeartbeat()
            RobolectricTestSync.awaitQuiet()
            pass(seconds = 60)
        }
        RobolectricTestSync.awaitQuiet()

        assertEquals(1, server.socketCount)
    }

    @Test
    fun aSlowConnectionIsGivenLongerAfterItWasDropped() {
        val app = syncedApp()
        app.sendHeartbeat()
        pass(seconds = 11)
        app.awaitChannels(sockets = 2)

        app.sendHeartbeat()
        pass(seconds = 19)
        answerHeartbeat()
        assertEquals("twice as long this time", 2, server.socketCount)

        // The answer was late, so the longer time stays.
        app.sendHeartbeat()
        pass(seconds = 19)
        answerHeartbeat()
        assertEquals(2, server.socketCount)

        app.sendHeartbeat()
        answerHeartbeat()
        app.sendHeartbeat()
        pass(seconds = 11)
        app.awaitChannels(sockets = 3)
    }

    @Test
    fun aServerThatNeverAnswersIsNotAskedMoreAndMoreOften() {
        val app = syncedApp()

        listOf(10L, 20L, 40L, 80L, 160L, 160L).forEachIndexed { dropped, allowed ->
            app.sendHeartbeat()
            pass(seconds = allowed - 1)
            assertEquals("not before $allowed seconds", dropped + 1, server.socketCount)
            pass(seconds = 2)
            app.awaitChannels(sockets = dropped + 2)
            RobolectricTestSync.awaitQuiet()
        }
    }

    @Test
    fun aNewDefaultNetworkReplacesTheSocketWithoutWaiting() {
        val app = syncedApp()
        val old = server.socket

        becomeDefault(network = 101)
        pass(seconds = 1)
        RobolectricTestSync.awaitQuiet()

        assertEquals("without Simperium's retry delay", 2, server.socketCount)
        app.awaitChannels(sockets = 2)
        assertTrue("no second socket beside the first", old.isClosed)
        app.writeAndSync()
    }

    @Test
    fun aNewNetworkConnectsAfterTheSocketWasAlreadyLost() {
        val app = syncedApp()
        // Without Simperium's own retry, which leaves only the network to bring it back.
        app.disconnect()

        becomeDefault(network = 101)
        pass(seconds = 1)

        app.awaitChannels(sockets = 2)
        app.writeAndSync()
    }

    @Test
    fun severalNetworkCallbacksReplaceTheSocketOnce() {
        val app = syncedApp()

        becomeDefault(network = 101)
        becomeDefault(network = 101)
        becomeDefault(network = 102)
        pass(seconds = 1)
        app.awaitChannels(sockets = 2)
        becomeDefault(network = 102)
        pass(seconds = 5)
        RobolectricTestSync.awaitQuiet()

        assertEquals(2, server.socketCount)
    }

    @Test
    fun theNetworkThatTheSocketIsOnKeepsIt() {
        val app = syncedApp()

        connectivity.networkCallbacks().forEach { it.onAvailable(connectivity.activeNetwork!!) }
        pass(seconds = 5)
        RobolectricTestSync.awaitQuiet()

        assertEquals(1, server.socketCount)
        assertTrue("watched", connectivity.networkCallbacks().isNotEmpty())
        app.assertSyncedWith(ACCOUNT)
    }

    @Test
    fun aStoppedSimperiumIsLeftAlone() {
        val app = syncedApp()
        app.sendHeartbeat()

        app.buckets.values.forEach { it.stop() }
        becomeDefault(network = 101)
        pass(seconds = 300)
        RobolectricTestSync.awaitQuiet()

        assertEquals(1, server.socketCount)
        assertTrue("nothing left to wake the app", connectivity.networkCallbacks().isEmpty())
    }

    @Test
    fun nothingReconnectsAfterALogout() {
        val app = syncedApp()
        app.sendHeartbeat()

        app.logOut()
        RobolectricTestSync.awaitQuiet()
        becomeDefault(network = 101)
        pass(seconds = 300)
        RobolectricTestSync.awaitQuiet()

        assertEquals(1, server.socketCount)
    }

    @Test
    fun nothingReconnectsAfterTheServerRejectsTheLogin() {
        val app = syncedApp()
        app.sendHeartbeat()

        server.await {
            server.socket.buckets.keys.forEach { server.socket.receive("$it:auth:{\"code\":401,\"msg\":\"token\"}") }
        }
        RobolectricTestSync.awaitQuiet()
        becomeDefault(network = 101)
        pass(seconds = 300)
        RobolectricTestSync.awaitQuiet()

        assertEquals(1, server.socketCount)
    }

    @Test
    fun aDeadSocketIsNotReplacedWhileOffline() {
        val app = syncedApp()
        val online = connectivity.activeNetworkInfo!!
        server.socket.die()
        setNetwork(null)

        app.sendHeartbeat()
        pass(seconds = 11)
        // Longer than Simperium's retry delay, which runs in real time.
        RobolectricTestSync.awaitQuiet(PAST_RETRY_DELAY)
        assertEquals(1, server.socketCount)

        setNetwork(online)
        app.reconnect()
        app.awaitChannels(sockets = 2)
    }

    @Test
    fun aConnectThatTimesOutIsTriedAgain() {
        val app = syncedApp()
        server.connectFailure = TimeoutException()
        server.await { server.socket.disconnect() }
        app.waitUntil("the connect has failed") { server.failedConnects == 1 }

        server.connectFailure = null

        app.awaitChannels(sockets = 2)
    }

    @Test
    fun aServerThatKeepsRefusingIsAskedLessOften() {
        val app = syncedApp()
        server.connectFailure = Exception("Unable to complete websocket handshake")
        server.await { server.socket.disconnect() }
        app.waitUntil("two connects have failed") { server.failedConnects == 2 }

        // Longer than Simperium's retry delay, which runs in real time. The wait of its own runs on the looper's clock.
        RobolectricTestSync.awaitQuiet(PAST_RETRY_DELAY)
        assertEquals("held back", 2, server.failedConnects)

        pass(seconds = 3)
        app.waitUntil("the third connect has failed") { server.failedConnects == 3 }
        server.connectFailure = null
        pass(seconds = 6)
        app.awaitChannels(sockets = 2)
    }

    @Test
    fun aStoppedSimperiumStopsTryingToConnect() {
        val app = syncedApp()
        server.connectFailure = IOException("refused")
        server.await { server.socket.disconnect() }
        app.waitUntil("a connect has failed") { server.failedConnects == 1 }

        app.buckets.values.forEach { it.stop() }
        RobolectricTestSync.awaitQuiet(PAST_RETRY_DELAY)

        assertEquals(1, server.failedConnects)
        server.connectFailure = null
        app.start()
        app.awaitChannels(sockets = 2)
    }

    @Test
    fun aStopGivesUpTheConnectOnItsWay() {
        val app = syncedApp()
        server.hangsConnects = true
        server.await { server.socket.disconnect() }
        app.waitUntil("a connect hangs") { server.hungConnects.size == 1 }
        app.buckets.values.forEach { it.stop() }
        server.hangsConnects = false

        app.start()
        app.awaitChannels(sockets = 2)

        val late = server.openHungConnect()
        RobolectricTestSync.awaitQuiet()
        assertTrue("the late socket is closed", late.isClosed)
        app.writeAndSync()
    }

    @Test
    fun aNewNetworkStartsAnotherConnectWhileOneHangs() {
        val app = syncedApp()
        server.hangsConnects = true
        server.await { server.socket.disconnect() }
        app.waitUntil("a connect hangs") { server.hungConnects.size == 1 }
        server.hangsConnects = false

        becomeDefault(network = 101)
        pass(seconds = 1)
        app.awaitChannels(sockets = 2)

        val late = server.openHungConnect()
        RobolectricTestSync.awaitQuiet()
        assertTrue("the late socket is closed", late.isClosed)
        app.writeAndSync()
        assertEquals(2, server.socketCount)
    }

    // It can be on the socket's thread while the socket is given up on, and then finds Simperium's timer cancelled.
    @Test
    fun whatIsStillOnItsWayFromALostSocketIsSkipped() {
        lateinit var socket: ConnectionListener
        val library = object : ConnectionListener {
            override fun onConnect(connection: Connection) = Unit
            override fun onDisconnect(exception: Exception?) = Unit
            override fun onError(exception: Exception) = Unit
            override fun onMessage(message: String) = Timer().run {
                cancel()
                schedule(1) {}
            }.let {}
        }
        BackgroundWrites().guardSockets { socket = it }.connect(library)
        assertThrows(IllegalStateException::class.java) { socket.onMessage("h:1") }

        socket.onDisconnect(null)

        socket.onMessage("h:1")
    }

    private fun syncedApp() = SyncedApp(context, server).also {
        apps.add(it)
        it.logIn(ACCOUNT)
        it.assertSyncedWith(ACCOUNT)
        RobolectricTestSync.awaitQuiet()
    }

    // SyncedApp.write waits for a change that the server has not answered yet.
    private fun SyncedApp.writeAndSync() {
        server.holdsAnswers = true
        write(KEY, "typed")
        server.holdsAnswers = false
        server.await { server.sendHeldAnswers() }
        assertSyncedWith(ACCOUNT)
    }

    private fun SyncedApp.assertEachAppliedOnce() = server.await {
        buckets.keys.forEach { bucket ->
            val changes = server.account(ACCOUNT).changesOf(bucket).count { it.getString("id") == KEY }
            assertEquals("applied once in $bucket", 1, changes)
        }
    }

    private fun SyncedApp.manager(): WebSocketManager = ReflectionHelpers.getField(this, "sockets")

    // As Simperium's timer does after ten seconds without a message.
    private fun SyncedApp.sendHeartbeat() {
        ReflectionHelpers.callInstanceMethod<Unit>(manager(), "sendHeartbeat")
        RobolectricTestSync.awaitQuiet()
    }

    private fun answerHeartbeat() = server.await { server.socket.receive("h:1") }

    private fun SyncedApp.awaitChannels(sockets: Int) = waitUntil("socket $sockets has every channel") {
        server.await { server.socketCount >= sockets && server.socket.buckets.size == buckets.size }
    }.also { assertEquals(sockets, server.socketCount) }

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    // The shadow takes the active network's id from the type of its info.
    private fun becomeDefault(network: Int) {
        val connected = NetworkInfo.State.CONNECTED
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, network, 0, true, connected)
        setNetwork(info)
        connectivity.networkCallbacks().forEach { it.onAvailable(connectivity.activeNetwork!!) }
    }

    private fun ConnectivityManager.networkCallbacks() = shadowOf(this).networkCallbacks.toList()

    private fun setNetwork(info: NetworkInfo?) = shadowOf(connectivity).setActiveNetworkInfo(info)

    private fun sentCount() = server.requests.count { it.substringAfter(':').startsWith("c:") }

    companion object {
        private const val ACCOUNT = "owner"
        private const val KEY = "typed"
        private val PAST_RETRY_DELAY = Duration.ofSeconds(4)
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
