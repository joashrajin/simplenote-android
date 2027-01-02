package com.automattic.simplenote

import android.app.Application
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.repositories.SimperiumAccountRepository
import com.simperium.Simperium
import com.simperium.android.GhostStore
import com.simperium.android.GuardedAndroidClient
import com.simperium.android.WebSocketManager
import com.simperium.client.Bucket
import com.simperium.client.BucketObject
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Channel
import com.simperium.client.ChannelProvider
import com.simperium.client.ClientFactory
import com.simperium.client.GhostMissingException
import com.simperium.client.GhostStorageProvider
import com.simperium.client.User
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Logs out while Simperium's threads are busy with what the server sent, then logs in again. The app's own buckets and
 * repository run over Simperium's client, with its pool, sockets, channels and database. Only the server is a fake.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [ShadowHeartbeatTask::class])
class LogoutDuringSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    @Volatile
    private var ioThread: Thread? = null
    @Volatile
    private var isLoggingOut = false
    private lateinit var ioExecutor: ExecutorService
    private val server = FakeSimperiumServer()
    private val backgroundWrites = BackgroundWrites()
    private val crashes = CopyOnWriteArrayList<String>()
    private var defaultCrashHandler: Thread.UncaughtExceptionHandler? = null
    private lateinit var client: GuardedAndroidClient
    private lateinit var ghosts: PausingGhostStore
    private lateinit var sockets: WebSocketManager
    private lateinit var simperium: Simperium
    private lateinit var buckets: Map<String, Bucket<out BucketObject>>
    private lateinit var repository: SimperiumAccountRepository

    @Before
    fun logInAndDownload() {
        defaultCrashHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, crash ->
            // A thread left from an earlier test can find that test's pool stopped.
            if (crash !is RejectedExecutionException) {
                val report = "on thread ${thread.name}: ${crash.stackTraceToString()}"
                crashes.add(report)
                // Printed too, as a wait that fails first would hide it.
                PrintStream(FileOutputStream(FileDescriptor.err), true).print("Uncaught $report")
            }
        }
        client = GuardedAndroidClient(context, backgroundWrites::guardQueue) { backgroundWrites.guardSockets(server) }
        ghosts = PausingGhostStore(ReflectionHelpers.getField(client, "mDatabase"))
        simperium = Simperium.newClient(
            "app",
            "key",
            backgroundWrites.guard(
                object : ClientFactory by client {
                    override fun buildGhostStorageProvider(): GhostStorageProvider = ghosts

                    override fun buildChannelProvider(appId: String?): ChannelProvider =
                        client.buildChannelProvider(appId).also { sockets = it }
                }
            ),
        )
        val appBuckets = SimperiumBuckets(context, simperium)
        buckets = listOf(appBuckets.notes, appBuckets.tags, appBuckets.preferences, appBuckets.account)
            .associateBy { it.name }
        ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "logout-during-sync-io").also { ioThread = it }
        }
        repository = SimperiumAccountRepository(
            simperium,
            appBuckets.account,
            appBuckets.notes,
            appBuckets.tags,
            appBuckets.preferences,
            backgroundWrites,
            ioExecutor.asCoroutineDispatcher(),
            Dispatchers.Unconfined,
            context,
        )

        server.await {
            for (account in listOf(OLD_ACCOUNT, OTHER_ACCOUNT)) {
                for (bucket in buckets.keys) {
                    repeat(3) { number -> change(account, bucket, "$account-$number", "$account $bucket $number") }
                }
            }
        }
        logIn(OLD_ACCOUNT)
        assertHasEverythingOf(OLD_ACCOUNT)
    }

    @After
    fun stopThreads() {
        // Stopping the threads makes more.
        val crashesInTest = crashes.toList()
        ShadowHeartbeatTask.beforeSchedule = null
        ghosts.resume()
        changeThreads().forEach { it.interrupt() }
        ReflectionHelpers.getField<ExecutorService>(client, "mExecutor").shutdownNow()
        ioExecutor.shutdownNow()
        server.stop()
        Thread.setDefaultUncaughtExceptionHandler(defaultCrashHandler)
        assertEquals("crashes", "", crashesInTest.joinToString("\n"))
    }

    @Test
    fun aLogoutWhileAnswersAreStoredDoesNotCrashAndKeepsTheRestOut() {
        createInEveryBucket("own")
        val changes = server.await { buckets.keys.associateWith { changeAddAndDelete(it) } }
        // Each bucket's thread stops between the two reads that the version's write starts with.
        ghosts.pauseChangeThreads(buckets.size)
        server.onThread {
            server.sendHeldAnswers()
            changes.forEach { (bucket, change) -> server.socket.receive(bucket, change) }
        }
        ghosts.awaitPause()

        logOut()
        awaitChangeThreads()

        assertEquals("crashes", "", crashes.joinToString("\n"))
        assertEmpty()
        assertNextLoginsDownloadEverything()
    }

    @Test
    fun aDisconnectWhileAHeartbeatReplyIsHandledDoesNotThrow() {
        disconnectBeforeTheHeartbeatIsScheduled { server.socket.receive("h:1") }
    }

    @Test
    fun aDisconnectWhileAChannelsMessageIsHandledDoesNotThrow() {
        disconnectBeforeTheHeartbeatIsScheduled { server.socket.receive(buckets.keys.first(), "o:0") }
    }

    @Test
    fun aDisconnectWhileTheSocketConnectsDoesNotThrow() {
        disconnectBeforeTheHeartbeatIsScheduled { server.socket.open() }
    }

    @Test
    fun aCancelledHeartbeatTimerOnAnOpenConnectionStillThrows() {
        ShadowHeartbeatTask.beforeSchedule = { ReflectionHelpers.getField<Timer>(it, "mHeartbeatTimer").cancel() }

        val failure = assertThrows(ExecutionException::class.java) { server.await { server.socket.receive("h:1") } }

        assertEquals(IllegalStateException::class.java, failure.cause?.javaClass)
    }

    @Test
    fun anotherIllegalStateDuringADisconnectStillThrows() {
        ShadowHeartbeatTask.beforeSchedule = {
            it.disconnect()
            error("not the timer")
        }

        val failure = assertThrows(ExecutionException::class.java) { server.await { server.socket.receive("h:1") } }

        assertEquals("not the timer", failure.cause?.message)
    }

    @Test
    fun aPauseForAFullStoreWhileAHeartbeatReplyIsHandledDoesNotThrow() {
        ShadowHeartbeatTask.beforeSchedule = {
            // It closes the connection, which reports that on the main thread.
            backgroundWrites.pauseSync(true)
            ReflectionHelpers.callInstanceMethod<Unit>(
                it,
                "onDisconnect",
                ReflectionHelpers.ClassParameter.from(Exception::class.java, null),
            )
        }

        server.await { server.socket.receive("h:1") }
        backgroundWrites.pauseSync(false)
    }

    /** Runs [deliver] on the socket's thread, with the disconnect that a logout does while the timer is new. */
    private fun disconnectBeforeTheHeartbeatIsScheduled(deliver: () -> Unit) {
        var disconnected: WebSocketManager? = null
        ShadowHeartbeatTask.beforeSchedule = {
            it.disconnect()
            disconnected = it
        }

        server.await { deliver() }

        assertEquals(true, disconnected?.isDisconnected)
    }

    @Test
    fun changesWaitingForTheMainThreadAreNotStoredAfterTheLogout() {
        createInEveryBucket("own")
        // As an open editor does before a change is merged into its note.
        val waiting = CountDownLatch(buckets.size)
        buckets.values.forEach { waitForMainThreadBeforeUpdates(it, waiting) }
        val isWaiting = server.await {
            buckets.keys.forEach { server.socket.receive(it, changeAddAndDelete(it)) }
            waiting
        }.await(10, TimeUnit.SECONDS)
        assertTrue("every bucket waits for the main thread", isWaiting)
        // These arrive meanwhile. The socket's thread waits for the first bucket's.
        server.onThread {
            server.sendHeldAnswers()
            buckets.keys.forEach { server.socket.receive(it, changeAddAndDelete(it, "later")) }
        }

        logOut()
        assertEmpty()
        awaitChangeThreads()

        assertEmpty()
        assertNextLoginsDownloadEverything()
    }

    @Test
    fun changesLeftInTheQueueAreNotStoredAfterTheNextLogin() {
        createInEveryBucket("own")
        val socket = server.socket
        logOut()

        // The socket's thread had just taken these when the logout came. The bucket's thread isn't told, as the
        // channel has stopped, so they are still in its queue at the next login.
        server.await {
            buckets.keys.forEach { channel(it).receiveMessage(changeAddAndDelete(it)) }
        }
        assertEmpty()

        // The old socket can still deliver what was on its way.
        server.await {
            server.sendHeldAnswers()
            for (bucket in buckets.keys) {
                socket.receive(bucket, changeAddAndDelete(bucket, "later"))
                socket.receive(bucket, "e:$OLD_ACCOUNT-1.1\n" + JSONObject().put("data", content("old")))
                socket.receive(bucket, """i:{"current":"$OLD_ACCOUNT-3","index":[]}""")
                socket.receive(bucket, "auth:$OLD_ACCOUNT")
            }
        }
        awaitPool()
        assertEmpty()
        assertEquals(User.Status.NOT_AUTHORIZED, simperium.user.status)

        assertNextLoginsDownloadEverything()
    }

    // Simperium goes through these with a lock that the main thread doesn't take, and crashes if they change meanwhile.
    @Test
    fun aLogoutLeavesItToTheChangeThreadToForgetTheChangesThatWereSent() {
        createInEveryBucket("own")

        logOut()
        assertEquals(buckets.keys.associateWith { setOf("own") }, buckets.keys.associateWith(::sentChanges))

        server.holdsAnswers = false
        logIn(OTHER_ACCOUNT)
        assertHasEverythingOf(OTHER_ACCOUNT)
        assertEquals(buckets.keys.associateWith { emptySet<String>() }, buckets.keys.associateWith(::sentChanges))
    }

    @Test
    fun changesAreStoredAndSentAfterEveryLogin() {
        repeat(2) { round ->
            // One arrives ahead of the download, the others after it.
            server.onChannelStarted = { bucket ->
                server.socket.receive(bucket, message(change(OTHER_ACCOUNT, bucket, "early-$round", "early")))
            }
            logOut()
            logIn(OTHER_ACCOUNT)
            assertHasEverythingOf(OTHER_ACCOUNT)
            server.onChannelStarted = {}
            server.await {
                buckets.keys.forEach { server.socket.receive(it, changeAddAndDelete(it, "after-$round")) }
            }
            assertHasEverythingOf(OTHER_ACCOUNT)

            createInEveryBucket("own-$round")
            server.await { server.sendHeldAnswers() }
            assertHasEverythingOf(OTHER_ACCOUNT)
        }

        assertEquals("sent to the server", emptyList<String>(), server.requests.filter { "login/" in it })
    }

    @Test
    fun changesMadeWhileTheSocketWasGoneAreStored() {
        logOut()
        logIn(OTHER_ACCOUNT)
        assertHasEverythingOf(OTHER_ACCOUNT)

        server.await {
            server.socket.disconnect()
            buckets.keys.forEach { changeAddAndDelete(it) }
        }

        // Simperium connects again by itself.
        assertHasEverythingOf(OTHER_ACCOUNT)
    }

    /** In [name]'s bucket, another device changes one entity, adds one and deletes one. */
    private fun changeAddAndDelete(name: String, id: String = "new", account: String = accountOnServer()): String {
        val keys = server.account(account).entitiesOf(name).keys.toList()
        return message(
            change(account, name, keys[0], "changed $id"),
            change(account, name, "$account-$id", "added $id"),
            change(account, name, keys[1], null),
        )
    }

    private fun accountOnServer(): String = if (server.socket.account === server.account(OLD_ACCOUNT)) {
        OLD_ACCOUNT
    } else {
        OTHER_ACCOUNT
    }

    private fun change(account: String, bucket: String, key: String, text: String?): JSONObject =
        server.change(server.account(account), bucket, key, text?.let(::content))

    private fun content(text: String): JSONObject = JSONObject().put("content", text)

    private fun message(vararg changes: JSONObject): String = "c:" + JSONArray(changes.toList())

    // The server has these, but its answers wait.
    private fun createInEveryBucket(key: String) {
        server.holdsAnswers = true
        buckets.values.forEach { create(it, key) }
        waitUntil("the server has what was created here") {
            server.await { buckets.keys.all { key in server.account(accountOnServer()).entitiesOf(it) } }
        }
    }

    private fun create(bucket: Bucket<out BucketObject>, key: String) =
        bucket.newObject(key).apply { setProperty("content", "created here") }.save()

    private fun <T : BucketObject> waitForMainThreadBeforeUpdates(bucket: Bucket<T>, waiting: CountDownLatch) {
        var hasWaited = false
        bucket.addOnBeforeUpdateObjectListener { _, _ ->
            if (!hasWaited) {
                hasWaited = true
                val task = FutureTask({}, Unit)
                Handler(Looper.getMainLooper()).post(task)
                waiting.countDown()
                task.get()
            }
        }
    }

    // As Simplenote does when an activity resumes.
    private fun logIn(account: String) {
        runBlocking { repository.loginWithToken(account, account) }
        buckets.values.forEach { it.start() }
    }

    private fun logOut() = runBlocking {
        isLoggingOut = true
        try {
            repository.logout()
        } finally {
            isLoggingOut = false
        }
    }

    private fun assertEmpty() {
        for ((name, bucket) in buckets) {
            assertEquals("$name objects", emptySet<String>(), keys(bucket))
            assertEquals("$name version", null, ghosts.getChangeVersion(bucket))
        }
        assertEquals("ghosts", 0, ghosts.count())
    }

    private fun assertNextLoginsDownloadEverything() {
        server.holdsAnswers = false
        for (account in listOf(OTHER_ACCOUNT, OLD_ACCOUNT, OLD_ACCOUNT)) {
            logIn(account)
            assertHasEverythingOf(account)
            // What is left of the last login would come now.
            awaitChangeThreads()
            awaitPool()
            assertHasEverythingOf(account)
            logOut()
            assertEmpty()
        }
    }

    private fun assertHasEverythingOf(account: String) {
        var expected = emptyMap<String, Any?>()
        var actual = emptyMap<String, Any?>()
        val deadline = System.currentTimeMillis() + 10_000

        do {
            idle()
            expected = server.await {
                buckets.keys.associateWith { name ->
                    val entities = server.account(account).entitiesOf(name).mapValues { (_, entity) ->
                        "${entity.version} ${entity.data.getString("content")}"
                    }
                    entities to server.account(account).changeVersion(name)
                }
            }
            actual = buckets.mapValues { (_, bucket) -> stored(bucket) to ghosts.getChangeVersion(bucket) }
        } while (expected != actual && System.currentTimeMillis() < deadline)

        assertEquals(expected, actual)
    }

    /** The version and content of every object. Its ghost has the same content once it is synced. */
    private fun stored(bucket: Bucket<out BucketObject>): Map<String, String> = keys(bucket).associateWith { key ->
        try {
            val content = bucket.get(key).getProperty("content")
            val ghost = ghosts.getGhost(bucket, key)
            val syncedContent = ghost.diffableValue.opt("content")
            if (content == syncedContent) "${ghost.version} $content" else "$content, but synced as $syncedContent"
        } catch (_: GhostMissingException) {
            "no ghost"
        } catch (_: BucketObjectMissingException) {
            "gone"
        }
    }

    private fun keys(bucket: Bucket<out BucketObject>): Set<String> = bucket.allObjects().use { cursor ->
        buildSet { while (cursor.moveToNext()) add(cursor.simperiumKey) }
    }

    private fun channel(bucket: String): Channel =
        ReflectionHelpers.getField<Map<Int, Channel>>(sockets, "mChannels").values.single { it.bucketName == bucket }

    /** The keys of the changes that the server hasn't answered. */
    private fun sentChanges(bucket: String): Set<String> {
        val processor = ReflectionHelpers.getField<Any>(channel(bucket), "mChangeProcessor")
        return ReflectionHelpers.getField<Map<String, *>>(processor, "mPendingChanges").keys.toSet()
    }

    private fun changeThreads(): List<Thread> =
        Thread.getAllStackTraces().keys.filter { it.name.startsWith("simperium.processor.") }

    private fun awaitChangeThreads() {
        // A socket's thread that waited for one of them hands over its changes first.
        waitUntil("the socket's thread is done") { isDoneSoon { server.onThread(it) } }
        waitUntil("the changes are processed") {
            changeThreads().none { thread -> thread.stackTrace.any { it.methodName == "processRemoteChanges" } }
        }
    }

    private fun isDoneSoon(handOver: (() -> Unit) -> Unit): Boolean {
        val isDone = CountDownLatch(1)
        handOver { isDone.countDown() }
        return isDone.await(100, TimeUnit.MILLISECONDS)
    }

    private fun awaitPool() {
        val pool = ReflectionHelpers.getField<ExecutorService>(client, "mExecutor")
        val tasks = List(POOL_TASKS) { pool.submit { Thread.sleep(5) } }
        tasks.forEach { it.get(10, TimeUnit.SECONDS) }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (true) {
            idle()
            if (condition()) return
            assertTrue("Timed out waiting until $what", System.currentTimeMillis() < deadline)
            Thread.sleep(10)
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Simperium's store, which can stop the threads that write a version between the two reads they start with. */
    private inner class PausingGhostStore(private val database: SQLiteDatabase) : GhostStore(database) {
        @Volatile
        private var paused: CountDownLatch? = null

        @Volatile
        private var isResumed = false
        private val versionReads = ThreadLocal<Int>()

        fun pauseChangeThreads(count: Int) {
            paused = CountDownLatch(count)
        }

        fun awaitPause() = assertTrue("every bucket stores a version", paused!!.await(10, TimeUnit.SECONDS))

        fun resume() {
            isResumed = true
        }

        fun count(): Int = database.rawQuery("SELECT * FROM ghosts", null).use { it.count }

        override fun hasChangeVersion(bucket: Bucket<*>?): Boolean {
            versionReads.set(0)
            return super.hasChangeVersion(bucket)
        }

        override fun queryChangeVersion(bucket: Bucket<*>?): Cursor {
            val reads = (versionReads.get() ?: 0) + 1
            versionReads.set(reads)
            val latch = paused

            if (reads == 2 && latch != null && Thread.currentThread().name.startsWith("simperium.processor.")) {
                latch.countDown()
                // Until the logout waits for this thread, or has emptied the store.
                while (!isResumed && !(isLoggingOut && ioThread?.state == Thread.State.WAITING) && !isEmptied(bucket)) {
                    Thread.sleep(1)
                }
            }

            return super.queryChangeVersion(bucket)
        }

        private fun isEmptied(bucket: Bucket<*>?): Boolean = super.queryChangeVersion(bucket).use { it.count == 0 }
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val OLD_ACCOUNT = "old"
        private const val OTHER_ACCOUNT = "other"
        private const val POOL_TASKS = 64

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

/**
 * Simperium makes the heartbeat's task between making its timer and scheduling it, so this runs at the point where
 * a disconnect on another thread can cancel the timer.
 */
@Implements(className = "com.simperium.android.WebSocketManager\$3", isInAndroidSdk = false)
class ShadowHeartbeatTask {
    @RealObject
    private lateinit var task: TimerTask

    @Implementation
    @Suppress("FunctionName")
    fun __constructor__(manager: WebSocketManager) {
        Shadow.invokeConstructor(
            task.javaClass as Class<Any>,
            task,
            ReflectionHelpers.ClassParameter.from(WebSocketManager::class.java, manager),
        )
        beforeSchedule?.also { beforeSchedule = null }?.invoke(manager)
    }

    companion object {
        @Volatile
        var beforeSchedule: ((WebSocketManager) -> Unit)? = null
    }
}
