package com.automattic.simplenote

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.SimperiumAccountRepository
import com.simperium.Simperium
import com.simperium.android.GuardedAndroidClient
import com.simperium.android.QueueSerializer
import com.simperium.android.WebSocketManager
import com.simperium.client.Bucket
import com.simperium.client.BucketObject
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Change
import com.simperium.client.Channel
import com.simperium.client.ChannelProvider
import com.simperium.client.ClientFactory
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import java.util.TimerTask
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor

/**
 * One process of the app, as far as syncing goes: its buckets and account repository over Simperium's client, with the
 * database and login in [context]. Without [isGuarded], [BackgroundWrites] has no part in it.
 */
class SyncedApp(
    context: Context,
    private val server: FakeSimperiumServer,
    isGuarded: Boolean = true,
    poolThreads: Int? = null,
) {
    /** Run on Simperium's threads before a ghost is read, and after one is saved. A test can stop a task there. */
    @Volatile
    var beforeGetGhost: (bucket: String, key: String) -> Unit = { _, _ -> }

    @Volatile
    var afterSaveGhost: (bucket: String, key: String) -> Unit = { _, _ -> }

    private val backgroundWrites = BackgroundWrites()
    private val client = if (isGuarded) {
        GuardedAndroidClient(context, backgroundWrites::guardQueue) { backgroundWrites.guardSockets(server) }
    } else {
        GuardedAndroidClient(context, { it }) { server }
    }
    private lateinit var sockets: WebSocketManager
    private val repository: SimperiumAccountRepository
    val buckets: Map<String, Bucket<out BucketObject>>
    val noteSyncTimes: SyncTimes<Note>

    init {
        // Otherwise it has a thread less than the machine has cores, and one that a test stops can be its only one.
        poolThreads?.let { ReflectionHelpers.setField(client, "mExecutor", Executors.newFixedThreadPool(it)) }
        val factory = object : ClientFactory by client {
            override fun buildChannelProvider(appId: String?): ChannelProvider =
                client.buildChannelProvider(appId).also { sockets = it }

            override fun buildGhostStorageProvider(): GhostStorageProvider = hooked(client.buildGhostStorageProvider())
        }
        val simperium = Simperium.newClient("app", "key", if (isGuarded) backgroundWrites.guard(factory) else factory)
        val appBuckets = SimperiumBuckets(context, simperium, client::restoredKeys)
        noteSyncTimes = appBuckets.noteSyncTimes
        buckets = listOf(appBuckets.notes, appBuckets.tags, appBuckets.preferences, appBuckets.account)
            .associateBy { it.name }
        repository = SimperiumAccountRepository(
            simperium,
            appBuckets.account,
            appBuckets.notes,
            appBuckets.tags,
            appBuckets.preferences,
            backgroundWrites,
            Dispatchers.IO,
            Dispatchers.Unconfined,
            context,
        )
    }

    private fun hooked(ghosts: GhostStorageProvider) = object : GhostStorageProvider by ghosts {
        override fun getGhost(bucket: Bucket<*>, key: String): Ghost {
            beforeGetGhost(bucket.name, key)
            return ghosts.getGhost(bucket, key)
        }

        override fun saveGhost(bucket: Bucket<*>, ghost: Ghost) {
            ghosts.saveGhost(bucket, ghost)
            afterSaveGhost(bucket.name, ghost.simperiumKey)
        }
    }

    fun logIn(account: String) {
        runBlocking { repository.loginWithToken(account, account) }
        start()
    }

    /** As Simplenote does when an activity resumes. */
    fun start() = buckets.values.forEach { it.start() }

    fun logOut() = runBlocking { repository.logout() }

    /** Drops the connection until [reconnect]. Simperium itself would try again after three seconds. */
    fun disconnect() = server.await {
        server.socket.disconnect()
        ReflectionHelpers.callInstanceMethod<Unit>(sockets, "cancelReconnect")
    }

    fun reconnect() = sockets.connect()

    /** Ends the threads. What they had stored stays. */
    fun kill() {
        for (processor in buckets.keys.map(::processor)) {
            ReflectionHelpers.getField<Thread?>(processor, "mThread")?.apply {
                interrupt()
                join(5_000)
            }
        }
        sockets.disconnect()
        ReflectionHelpers.getField<ExecutorService>(client, "mExecutor").shutdownNow()
    }

    /** Creates or changes an entity in every bucket, while the server doesn't answer changes. */
    fun write(key: String, text: String) = inEveryBucket(key, text) { bucket -> write(bucket, key, text) }

    private fun write(bucket: Bucket<out BucketObject>, key: String, text: String) {
        val entity = try {
            bucket.get(key)
        } catch (_: BucketObjectMissingException) {
            bucket.newObject(key)
        }
        entity.apply { setProperty("content", text) }.save()
    }

    fun delete(key: String) = inEveryBucket(key, null) { bucket -> bucket.get(key).delete() }

    // Until Simperium has it. Simplenote's next write of a note would otherwise be merged into this one.
    private fun inEveryBucket(key: String, text: String?, action: (Bucket<out BucketObject>) -> Unit) {
        val before = buckets.keys.associateWith { storedChanges(it) }
        buckets.values.forEach(action)
        waitUntil("$key is ${text ?: "deleted"} in every bucket") {
            buckets.all { (name, bucket) ->
                val (sent, queued) = storedChanges(name)
                val (sentBefore, queuedBefore) = before.getValue(name)
                content(bucket, key) == text && (sent + queued - sentBefore - queuedBefore).isNotEmpty()
            }
        }
    }

    fun content(bucket: Bucket<out BucketObject>, key: String): String? = try {
        bucket.get(key).getProperty("content") as String?
    } catch (_: BucketObjectMissingException) {
        null
    }

    fun channel(bucket: String): Channel =
        ReflectionHelpers.getField<Map<Int, Channel>>(sockets, "mChannels").values.single { it.bucketName == bucket }

    private fun processor(bucket: String): Any = ReflectionHelpers.getField(channel(bucket), "mChangeProcessor")

    /**
     * Waits until [bucket]'s thread sleeps. Simperium misses what arrives just before it does, and then sends a change
     * that was answered again five seconds later.
     */
    fun awaitSleep(bucket: String) {
        val thread = ReflectionHelpers.getField<Thread>(processor(bucket), "mThread")
        val deadline = System.currentTimeMillis() + 10_000
        while (thread.state != Thread.State.WAITING && System.currentTimeMillis() < deadline) Thread.sleep(1)
    }

    /** Does what each bucket's thread does with the changes that wait to be sent. */
    fun takeUpQueuedChanges() = buckets.keys.forEach {
        ReflectionHelpers.callInstanceMethod<Unit>(processor(it), "processLocalChanges")
    }

    /** The changes in [bucket] that were sent and not answered, by key. */
    fun sentChanges(bucket: String): Map<String, Change> =
        copy(ReflectionHelpers.getField<Map<String, Change>>(processor(bucket), "mPendingChanges")) { it.toMap() }

    /** The changes in [bucket] that wait to be sent. */
    fun queuedChanges(bucket: String): List<Change> = whileNotProcessing(bucket) {
        copy(ReflectionHelpers.getField<List<Change>>(processor(bucket), "mLocalQueue")) { it.toList() }
    }

    /** The changes that the server sent to [bucket] and its thread hasn't handled. */
    fun receivedChanges(bucket: String): List<JSONObject> =
        copy(ReflectionHelpers.getField<List<JSONObject>>(processor(bucket), "mRemoteQueue")) { it.toList() }

    // Simperium's collections are synchronized ones, which their threads go on changing.
    private fun <T : Any, R> copy(collection: T, copy: (T) -> R): R = synchronized(collection) { copy(collection) }

    // Simperium changes the queue only while it has this lock, also through iterators, which the list's own lock
    // doesn't cover.
    private fun <R> whileNotProcessing(bucket: String, read: () -> R): R =
        synchronized(ReflectionHelpers.getField<Any>(processor(bucket), "mLock")) { read() }

    // Both at once, so that a change can't move from one to the other in between.
    private fun waitingChanges(bucket: String): List<Change> =
        whileNotProcessing(bucket) { sentChanges(bucket).values + queuedChanges(bucket) }

    fun allWaitingChanges(): List<Change> = buckets.keys.flatMap(::waitingChanges)

    /** The ids of [bucket]'s changes that would still be there without the process: those sent, and the others. */
    fun storedChanges(bucket: String): Pair<Set<String>, Set<String>> {
        val database = ReflectionHelpers.getField<SQLiteDatabase>(client, "mDatabase")
        val stored = QueueSerializer(database).restore(buckets.getValue(bucket))
        return stored.pending.values.ids() to stored.queued.ids()
    }

    /** Waits until the buckets hold exactly what [account] has on the server, and the server has every change. */
    fun assertSyncedWith(account: String) {
        var expected = emptyMap<String, Any>()
        var actual = emptyMap<String, Any>()
        val deadline = System.currentTimeMillis() + 10_000

        do {
            idle()
            expected = server.await {
                buckets.keys.associateWith { name ->
                    server.account(account).entitiesOf(name).mapValues { it.value.data.getString("content") }
                }
            }
            actual = buckets.mapValues { (_, bucket) -> keys(bucket).associateWith { content(bucket, it) } }
        } while (expected != actual && System.currentTimeMillis() < deadline)

        assertEquals(expected, actual)
        waitUntil("the server has answered every change") { allWaitingChanges().isEmpty() }
    }

    private fun keys(bucket: Bucket<out BucketObject>): Set<String> = bucket.allObjects().use { cursor ->
        buildSet { while (cursor.moveToNext()) add(cursor.simperiumKey) }
    }

    fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (true) {
            idle()
            if (condition()) return
            assertTrue("Timed out waiting until $what", System.currentTimeMillis() < deadline)
            Thread.sleep(10)
        }
    }

    /** Until Simperium's pool has done all that it was handed. */
    fun awaitIdlePool() = waitUntil("the pool is idle") {
        val pool = ReflectionHelpers.getField<ThreadPoolExecutor>(client, "mExecutor")
        pool.activeCount == 0 && pool.queue.isEmpty()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}

fun Iterable<Change>.ids(): Set<String> = mapTo(HashSet()) { it.changeId }

/** Sends this change again after a while. Its cancel() tells whether it was still going to. */
val Change.timer: TimerTask
    get() = ReflectionHelpers.getField(this, "retryTimer")
