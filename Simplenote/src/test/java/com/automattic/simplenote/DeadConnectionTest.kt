package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.networking.Traffic
import com.simperium.android.WebSocketManager
import com.simperium.android.WebSocketManager.Connection
import com.simperium.android.WebSocketManager.ConnectionListener
import com.simperium.android.WebSocketManager.ConnectionProvider
import com.simperium.client.Bucket
import com.simperium.client.GhostStorageProvider
import org.json.JSONObject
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
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.io.IOException
import java.time.Duration
import java.util.Timer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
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
        assertTrue("still waiting for the answer", !dead.isClosed)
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
        assertTrue("twice as long this time", !server.socket.isClosed)
        answerHeartbeat()

        // The answer was late, so the longer time stays.
        app.sendHeartbeat()
        pass(seconds = 19)
        assertTrue(!server.socket.isClosed)
        answerHeartbeat()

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
            assertTrue("not before $allowed seconds", !server.socket.isClosed)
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

    // Simperium's retries run in real time, and what is held back waits for the looper's clock, which isn't moved.
    @Test
    fun aFailureAfterASuccessfulConnectIsToldAtOnce() {
        val app = syncedApp()
        server.connectFailure = Exception("Unable to complete websocket handshake")
        server.await { server.socket.disconnect() }
        app.waitUntil("two connects have failed") { server.failedConnects == 2 }
        server.connectFailure = null
        pass(seconds = 3)
        app.awaitChannels(sockets = 2)

        server.connectFailure = Exception("Unable to complete websocket handshake")
        server.await { server.socket.disconnect() }

        app.waitUntil("tried again without a wait of its own") { server.failedConnects == 4 }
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

    @Test
    fun channelsStartedOnAnOpenSocketStartAgainOnTheNextOne() {
        val app = appThatStartedWithAStoredLogin()
        app.start()
        app.awaitChannels(sockets = 2)
        app.assertSyncedWith(ACCOUNT)

        becomeDefault(network = 101)
        pass(seconds = 1)

        app.awaitChannels(sockets = 3)
        app.assertSendsAndReceives()
    }

    @Test
    fun aStoppedBucketDoesNotStartOnTheNextSocket() {
        val app = syncedApp()
        app.buckets.getValue("tag").stop()

        becomeDefault(network = 101)
        pass(seconds = 1)
        app.waitUntil("the other channels have started") {
            server.await { server.socketCount == 2 && server.socket.buckets.size == app.buckets.size - 1 }
        }
        RobolectricTestSync.awaitQuiet()

        assertTrue("tag" !in server.await { server.socket.buckets.values.toList() })
    }

    @Test
    fun aNetworkChangeBeforeSimperiumHasTakenTheSocket() = assertSyncsAfterANetworkChangeAt(Point.BEFORE_TAKING)

    @Test
    fun aNetworkChangeWhileTheChannelsStart() = assertSyncsAfterANetworkChangeAt(Point.BETWEEN_CHANNELS)

    @Test
    fun aNetworkChangeWhenTheChannelsHaveStarted() = assertSyncsAfterANetworkChangeAt(Point.AFTER_TAKING)

    @Test
    fun aDeliveryThatIsHeldUpDoesNotCostTheConnection() {
        val hold = Hold()
        val app = syncedApp(hold::around)
        val socket = server.socket
        server.answersHeartbeats = true
        hold.point = Point.DELIVERY
        server.onThread { socket.receive("h:1") }
        hold.awaitReached()

        app.sendHeartbeat()
        pass(seconds = 60)
        assertTrue("kept while the delivery goes on", !socket.isClosed)

        hold.release()
        RobolectricTestSync.awaitQuiet()
        pass(seconds = 60)
        RobolectricTestSync.awaitQuiet()
        assertEquals(1, server.socketCount)
        app.assertSendsAndReceives()
    }

    @Test
    fun aConnectionThatDiedDuringADeliveryIsStillReplaced() {
        val hold = Hold()
        val app = syncedApp(hold::around)
        val socket = server.socket
        hold.point = Point.DELIVERY
        server.onThread { socket.receive("h:1") }
        hold.awaitReached()
        app.sendHeartbeat()
        pass(seconds = 60)

        socket.die()
        hold.release()
        RobolectricTestSync.awaitQuiet()
        pass(seconds = 11)

        app.awaitChannels(sockets = 2)
        app.assertSendsAndReceives()
    }

    // One large message on a slow line: nothing is whole for minutes, while its bytes arrive.
    @Test
    fun aConnectionWithBytesStillArrivingIsKept() =
        assertKeptWhileBytesMove { it.copy(received = it.received + 20_000) }

    @Test
    fun aConnectionWithBytesStillLeavingIsKept() = assertKeptWhileBytesMove { it.copy(sent = it.sent + 40_000) }

    @Test
    fun theFewBytesOfALostConnectionDoNotKeepIt() {
        val app = syncedApp()

        app.sendHeartbeat()
        server.traffic = Traffic(received = 4_000, sent = 20_000)
        pass(seconds = 11)

        app.awaitChannels(sockets = 2)
        app.assertSendsAndReceives()
    }

    @Test
    fun whereBytesAreNotCountedTheWaitIsLongerAndStaysSo() {
        server.traffic = null
        val app = syncedApp()

        app.sendHeartbeat()
        pass(seconds = 29)
        assertTrue("not before 30 seconds", !server.socket.isClosed)
        pass(seconds = 2)
        app.awaitChannels(sockets = 2)
        RobolectricTestSync.awaitQuiet()

        app.sendHeartbeat()
        answerHeartbeat()
        app.sendHeartbeat()
        pass(seconds = 59)
        assertTrue("not before 60 seconds, also after an answer in time", !server.socket.isClosed)
        pass(seconds = 2)
        app.awaitChannels(sockets = 3)
        app.assertSendsAndReceives()
    }

    @Test
    fun aSocketLostWhileNoBucketWasStartedIsReplacedOnceOneIs() {
        val app = appThatStartedWithAStoredLogin()
        server.socket.die()
        app.sendHeartbeat()
        pass(seconds = 300)
        RobolectricTestSync.awaitQuiet()
        assertEquals("left alone", 2, server.socketCount)
        assertTrue("nothing left to wake the app", connectivity.networkCallbacks().isEmpty())

        app.start()
        RobolectricTestSync.awaitQuiet()
        pass(seconds = 11)

        app.awaitChannels(sockets = 3)
        app.assertSendsAndReceives()
    }

    @Test
    fun aNetworkChangedWhileNoBucketWasStartedIsSeenOnceOneIs() {
        val app = appThatStartedWithAStoredLogin()
        becomeDefault(network = 101)
        pass(seconds = 5)
        RobolectricTestSync.awaitQuiet()
        assertEquals("left alone", 2, server.socketCount)

        app.start()
        // As Android does when a callback is registered.
        connectivity.networkCallbacks().forEach { it.onAvailable(connectivity.activeNetwork!!) }
        pass(seconds = 1)

        app.awaitChannels(sockets = 3)
        app.assertSendsAndReceives()
    }

    @Test
    fun aConnectThatFailsWhileNoBucketIsStartedIsNotTriedAgain() {
        val app = appThatStartedWithAStoredLogin()
        server.connectFailure = Exception("Unable to complete websocket handshake")
        server.await { server.socket.disconnect() }
        app.waitUntil("a connect has failed") { server.failedConnects == 1 }

        pass(seconds = 60)
        RobolectricTestSync.awaitQuiet(PAST_RETRY_DELAY)
        assertEquals(1, server.failedConnects)

        server.connectFailure = null
        app.start()
        app.awaitChannels(sockets = 3)
        app.assertSendsAndReceives()
    }

    // Android 7 to 8.1 report the network under a VPN, while the active one stays the VPN's.
    @Test
    fun aCallbackForAnotherNetworkThanTheActiveOneKeepsTheSocket() {
        val app = syncedApp()

        connectivity.networkCallbacks().forEach { it.onAvailable(ShadowNetwork.newInstance(999)) }
        pass(seconds = 5)
        RobolectricTestSync.awaitQuiet()

        assertEquals(1, server.socketCount)
        app.assertSendsAndReceives()
    }

    @Test
    fun aStopWhileChannelsAreStartedAgainStartsNoneAfterwards() {
        val hold = Hold()
        val app = appThatStartedWithAStoredLogin(hold::around)
        app.start()
        app.awaitChannels(sockets = 2)
        hold.point = Point.BETWEEN_CHANNELS
        server.await { server.socket.disconnect() }
        hold.awaitReached()

        app.buckets.values.forEach { it.stop() }
        hold.release()

        app.assertStaysStopped(sockets = 3)
    }

    // The channel is started, and its first message is only sent once the stop is over.
    @Test
    fun aStopWhileAChannelIsStartingLeavesItStopped() {
        val hold = Hold()
        val app = syncedApp(ghostFault = hold::around)
        hold.point = Point.STARTING
        server.await { server.socket.disconnect() }
        hold.awaitReached()

        app.buckets.values.forEach { it.stop() }
        hold.release()

        app.assertStaysStopped(sockets = 2)
    }

    // The phone runs nothing for a while, and then looks at the wait before the socket's thread has read the reply.
    @Test
    fun aStallOfTheWholePhoneDoesNotDropTheConnection() {
        val app = syncedApp()
        val socket = server.socket
        app.sendHeartbeat()

        stall(seconds = 60)

        assertTrue("kept", !socket.isClosed)
        answerHeartbeat()
        pass(seconds = 60)
        assertTrue("kept", !socket.isClosed)
    }

    @Test
    fun aConnectionThatDiedDuringAStallIsStillDropped() {
        val app = syncedApp()
        val socket = server.socket
        app.sendHeartbeat()
        socket.die()

        stall(seconds = 60)
        pass(seconds = 11)

        assertTrue(socket.isClosed)
        app.awaitChannels(sockets = 2)
        app.assertSendsAndReceives()
    }

    @Test
    fun aStallThatEndsJustAfterTheWaitDoesNotDropTheConnection() {
        val app = syncedApp()
        val socket = server.socket
        app.sendHeartbeat()

        stall(seconds = 11)

        assertTrue("kept", !socket.isClosed)
        answerHeartbeat()
        pass(seconds = 60)
        assertTrue("kept", !socket.isClosed)
    }

    // The real socket posts what it sends to the main thread, so a blocked one holds the heartbeat back as well.
    @Test
    fun aHeartbeatThatABlockedMainThreadHeldBackCanStillBeAnswered() {
        val app = syncedApp()
        val socket = server.socket
        server.postsSends = true
        app.sendHeartbeat()

        stall(seconds = 11)

        assertTrue("kept", !socket.isClosed)
        app.waitUntil("the heartbeat has left") { server.await { server.requests.any { it.startsWith("h:") } } }
        answerHeartbeat()
        pass(seconds = 60)
        assertTrue("kept", !socket.isClosed)
    }

    @Test
    fun aSecondStallDoesNotMakeTheWaitStartAgain() {
        val app = syncedApp()
        val socket = server.socket
        app.sendHeartbeat()
        socket.die()

        stall(seconds = 60)
        stall(seconds = 60)

        assertTrue(socket.isClosed)
        app.awaitChannels(sockets = 2)
        app.assertSendsAndReceives()
    }

    // As when BackgroundWrites holds a change back: Simperium doesn't see it, and sends no other heartbeat.
    @Test
    fun aMessageThatSimperiumNeverSeesDoesNotEndTheWait() {
        var holdsBack = false
        val app = syncedApp({ sockets ->
            ConnectionProvider { listener ->
                sockets.connect(object : ConnectionListener by listener {
                    override fun onMessage(message: String) {
                        if (!holdsBack) listener.onMessage(message)
                    }
                })
            }
        })
        app.sendHeartbeat()
        holdsBack = true
        server.await { server.socket.receive("0:c:[]") }
        holdsBack = false
        server.socket.die()

        pass(seconds = 11)

        app.awaitChannels(sockets = 2)
        app.assertSendsAndReceives()
    }

    // Below what keeps a wait going step by step, so that only a long enough wait sees it.
    @Test
    fun aTransferJustBelowTheStepThresholdsIsLetThroughInTheEnd() =
        assertKeptAfterTwoDrops { it.copy(received = it.received + 12_000) }

    @Test
    fun anUploadJustBelowTheStepThresholdsIsLetThroughInTheEnd() =
        assertKeptAfterTwoDrops { it.copy(sent = it.sent + 20_000) }

    // A large change is sent again every five seconds, which can go on for as long as the server says nothing.
    @Test
    fun bytesThatOnlyLeaveDoNotKeepASilentConnectionForEver() {
        val app = syncedApp()
        val socket = server.socket
        app.sendHeartbeat()
        val send = { seconds: Int ->
            repeat(seconds / 10) {
                server.traffic = server.traffic!!.let { it.copy(sent = it.sent + 40_000) }
                pass(seconds = 10)
            }
        }

        send(20 * 60)
        server.await { server.socket.receive("0:c:[]") }
        RobolectricTestSync.awaitQuiet()
        send(29 * 60)
        assertTrue("kept for half an hour after the last message", !socket.isClosed)
        send(2 * 60)

        assertTrue(socket.isClosed)
        app.awaitChannels(sockets = 2)
        app.assertSendsAndReceives()
    }

    private fun assertKeptAfterTwoDrops(more: (Traffic) -> Traffic) {
        val app = syncedApp()
        val transfer = { seconds: Int ->
            repeat(seconds / 10) {
                server.traffic = more(server.traffic!!)
                pass(seconds = 10)
            }
        }

        // After 10 and 20 seconds there is too little to tell it from a lost connection.
        listOf(10, 20).forEachIndexed { dropped, limit ->
            app.sendHeartbeat()
            val socket = server.socket
            transfer(limit)
            pass(seconds = 1)
            assertTrue("dropped after $limit seconds", socket.isClosed)
            app.awaitChannels(sockets = dropped + 2)
            RobolectricTestSync.awaitQuiet()
        }
        app.sendHeartbeat()
        val socket = server.socket
        transfer(10 * 60)

        assertTrue("kept", !socket.isClosed)
    }

    private fun SyncedApp.assertStaysStopped(sockets: Int) {
        // Longer than Simperium's retry delay, which runs in real time.
        RobolectricTestSync.awaitQuiet(PAST_RETRY_DELAY)
        assertEquals(emptyList<String>(), buckets.keys.filter { channel(it).isStarted })
        assertEquals("no other socket", sockets, server.socketCount)
        assertTrue("nothing left to wake the app", connectivity.networkCallbacks().isEmpty())
    }

    private fun assertSyncsAfterANetworkChangeAt(point: Point) {
        val hold = Hold()
        val app = syncedApp(hold::around)
        hold.point = point
        server.await { server.socket.disconnect() }
        hold.awaitReached()

        becomeDefault(network = 101)
        pass(seconds = 1)
        hold.release()

        app.awaitChannels(sockets = 3)
        app.assertSendsAndReceives()
    }

    private fun assertKeptWhileBytesMove(more: (Traffic) -> Traffic) {
        val app = syncedApp()
        val socket = server.socket
        app.sendHeartbeat()

        repeat(12) {
            server.traffic = more(server.traffic!!)
            pass(seconds = 10)
        }
        assertTrue("kept while bytes move", !socket.isClosed)
        answerHeartbeat()
        pass(seconds = 60)
        RobolectricTestSync.awaitQuiet()
        assertEquals(1, server.socketCount)
        app.assertSendsAndReceives()
    }

    // As after Android has started the process, where Simperium connects before any bucket is started.
    private fun appThatStartedWithAStoredLogin(
        hook: (ConnectionProvider) -> ConnectionProvider = { it },
    ): SyncedApp {
        syncedApp().kill()
        return SyncedApp(context, server, socketHook = hook).also { app ->
            apps.add(app)
            app.waitUntil("the socket is open") { server.socketCount == 2 }
            RobolectricTestSync.awaitQuiet()
        }
    }

    private fun SyncedApp.assertSendsAndReceives() {
        RobolectricTestSync.awaitQuiet()
        val sentBefore = sentCount()
        writeAndSync()
        buckets.keys.forEach { bucket ->
            val account = server.await { server.account(ACCOUNT) }
            val data = JSONObject().put("content", "theirs")
            server.push(account, bucket, server.await { server.change(account, bucket, "theirs", data) })
        }
        waitUntil("the other device's changes arrive") { buckets.values.all { content(it, "theirs") == "theirs" } }
        RobolectricTestSync.awaitQuiet()
        assertEquals("each sent once", sentBefore + buckets.size, sentCount())
        assertEachAppliedOnce()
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

    private fun syncedApp(
        hook: (ConnectionProvider) -> ConnectionProvider = { it },
        ghostFault: (GhostStorageProvider) -> GhostStorageProvider = { it },
    ) = SyncedApp(context, server, ghostFault = ghostFault, socketHook = hook).also {
        apps.add(it)
        it.logIn(ACCOUNT)
        it.assertSyncedWith(ACCOUNT)
        RobolectricTestSync.awaitQuiet()
    }

    private enum class Point { BEFORE_TAKING, STARTING, BETWEEN_CHANNELS, AFTER_TAKING, DELIVERY }

    // Stops the socket's thread once, at the point that is asked for.
    private class Hold {
        @Volatile
        var point: Point? = null

        private val reached = CountDownLatch(1)
        private val released = CountDownLatch(1)

        fun awaitReached() = assertTrue("the socket's thread is held", reached.await(10, TimeUnit.SECONDS))

        fun release() = released.countDown()

        private fun at(here: Point) {
            if (point != here) return
            point = null
            reached.countDown()
            released.await()
        }

        // A channel reads this after it has noted that it is started, and before it says so to the server.
        fun around(ghosts: GhostStorageProvider) = object : GhostStorageProvider by ghosts {
            override fun getChangeVersion(bucket: Bucket<*>?): String? {
                if (Thread.currentThread().name == FakeSimperiumServer.THREAD_NAME) at(Point.STARTING)
                return ghosts.getChangeVersion(bucket)
            }
        }

        fun around(sockets: ConnectionProvider) = ConnectionProvider { listener ->
            sockets.connect(object : ConnectionListener by listener {
                override fun onConnect(connection: Connection) {
                    at(Point.BEFORE_TAKING)
                    listener.onConnect(object : Connection by connection {
                        override fun send(message: String) {
                            connection.send(message)
                            if (":init:" in message) at(Point.BETWEEN_CHANNELS)
                        }
                    })
                    at(Point.AFTER_TAKING)
                }

                override fun onMessage(message: String) {
                    at(Point.DELIVERY)
                    listener.onMessage(message)
                }
            })
        }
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

    // The clock moves on with nothing run, and what is then overdue runs late.
    private fun stall(seconds: Long) {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(seconds))
        shadowOf(Looper.getMainLooper()).idle()
    }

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
