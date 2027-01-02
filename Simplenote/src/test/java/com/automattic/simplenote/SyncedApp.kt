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
import com.simperium.android.WebSocketManager.ConnectionProvider
import com.simperium.client.Bucket
import com.simperium.client.BucketObject
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketSchema
import com.simperium.client.Change
import com.simperium.client.Channel
import com.simperium.client.ChannelProvider
import com.simperium.client.ClientFactory
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider
import com.simperium.storage.StorageProvider.BucketStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import java.util.TimerTask
import java.util.concurrent.ExecutorService
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor

/**
 * One process of the app, as far as syncing goes: its buckets and account repository over Simperium's client, with the
 * database and login in [context]. Without [isGuarded], [BackgroundWrites] has no part in it.
 */
class SyncedApp(
    context: Context,
    private val server: FakeSimperiumServer,
    isGuarded: Boolean = true,
    /** Goes between the guard of the queue of changes and the queue, to fail its writes. */
    queueFault: (Channel.Serializer) -> Channel.Serializer = { it },
    /** Go between the guard and the stores, to fail their writes. */
    storeFault: (BucketStore<*>) -> BucketStore<*> = { it },
    ghostFault: (GhostStorageProvider) -> GhostStorageProvider = { it },
    /** Goes between Simperium and everything that watches or guards its sockets. */
    socketHook: (ConnectionProvider) -> ConnectionProvider = { it },
) {
    private val backgroundWrites = BackgroundWrites()
    private val client = if (isGuarded) {
        GuardedAndroidClient(context, { backgroundWrites.guardQueue(queueFault(it)) }) {
            socketHook(backgroundWrites.guardSockets(it))
        }
    } else {
        GuardedAndroidClient(context, { it }) { socketHook(it) }
    }.also {
        it.sockets = server
        it.traffic = { server.traffic }
    }
    private lateinit var sockets: WebSocketManager

    /** How often the user was told that there was no room for a change. */
    @Volatile
    var droppedWrites = 0
        private set

    /** Where the buckets are stored. */
    val database: SQLiteDatabase get() = client.database
    private val repository: SimperiumAccountRepository
    private val appBuckets: SimperiumBuckets
    val buckets: Map<String, Bucket<out BucketObject>>
    val noteSyncTimes: SyncTimes<Note>

    init {
        val factory = object : ClientFactory by client {
            override fun buildChannelProvider(appId: String?): ChannelProvider =
                client.buildChannelProvider(appId).also { sockets = it }

            override fun buildStorageProvider(): StorageProvider = faulty(client.buildStorageProvider(), storeFault)

            override fun buildGhostStorageProvider(): GhostStorageProvider =
                ghostFault(client.buildGhostStorageProvider())
        }
        val guarded = if (isGuarded) {
            backgroundWrites.guard(factory, client.database) { droppedWrites++ }
        } else {
            factory
        }
        val simperium = Simperium.newClient("app", "key", guarded)
        val writes = backgroundWrites.takeIf { isGuarded }
        appBuckets = SimperiumBuckets(context, simperium, client::restoredKeys, writes)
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

    @Suppress("UNCHECKED_CAST")
    private fun faulty(provider: StorageProvider, fault: (BucketStore<*>) -> BucketStore<*>) =
        object : StorageProvider {
            override fun <T : Syncable> createStore(name: String?, schema: BucketSchema<T>?): BucketStore<T> =
                fault(provider.createStore(name, schema)) as BucketStore<T>
        }

    fun logIn(account: String) {
        runBlocking { repository.loginWithToken(account, account) }
        start()
    }

    /** As Simplenote does when an activity resumes. */
    fun start() = buckets.values.forEach { it.start() }

    fun logOut() = runBlocking {
        repository.rememberLogout()
        repository.logout()
    }

    fun finishLogout() = runBlocking { repository.finishLogout() }

    /** A sign-in without the sync that would follow. */
    fun signIn(account: String): Boolean = runBlocking { repository.loginWithToken(account, account) }

    fun rememberLogout() = runBlocking { repository.rememberLogout() }

    fun changeVersions(): Int = client.database.rawQuery("SELECT COUNT(*) FROM changeVersions", null).use {
        it.moveToFirst()
        it.getInt(0)
    }

    fun execSql(sql: String) = client.database.execSQL(sql)

    fun content(key: String): String? = content(buckets.getValue("note"), key)

    /** Stores a note without waiting for a server, as with nobody signed in. */
    fun create(key: String) {
        create(buckets.getValue("note"), key, "text")
        waitUntil("$key is stored") { content(key) != null }
    }

    /** Drops the connection until [reconnect]. Simperium itself would try again after three seconds. */
    fun disconnect() = server.await {
        server.socket.disconnect()
        ReflectionHelpers.callInstanceMethod<Unit>(sockets, "cancelReconnect")
    }

    fun reconnect() = sockets.connect()

    fun awaitSyncTimesLoad() = appBuckets.awaitSyncTimesLoad()

    fun flushSyncTimesAndAwait() = appBuckets.flushSyncTimesAndAwait()

    fun resendUnanswered() = backgroundWrites.resendUnanswered()

    /** Keeps Simperium's pool from starting what it is handed. Each permit released frees one of its threads. */
    fun holdPool(): Semaphore {
        val threads = Semaphore(0)
        repeat(pool.corePoolSize) {
            pool.execute {
                try {
                    threads.acquire()
                } catch (_: InterruptedException) {
                    // [kill] ends the pool.
                }
            }
        }
        return threads
    }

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
        appBuckets.close()
    }

    /** Creates or changes an entity in every bucket, while the server doesn't answer changes. */
    fun write(key: String, text: String) = inEveryBucket(key, text) { bucket -> write(bucket, key, text) }

    private fun create(bucket: Bucket<out BucketObject>, key: String, text: String) =
        bucket.newObject(key).apply { setProperty("content", text) }.save()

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
        val processor = processor(bucket)
        val deadline = System.currentTimeMillis() + 10_000
        // Simperium can still be about to start the thread.
        fun isAsleep() =
            ReflectionHelpers.getField<Thread?>(processor, "mThread")?.state == Thread.State.WAITING
        while (!isAsleep() && System.currentTimeMillis() < deadline) Thread.sleep(1)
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

    /** Simperium's own pool, on which the stores are written. */
    val pool: ThreadPoolExecutor get() = ReflectionHelpers.getField(client, "mExecutor")

    /** Whether a store is being written, or is about to be with what has arrived. */
    fun isWriting(): Boolean {
        return pool.activeCount > 0 || pool.queue.isNotEmpty() ||
            buckets.keys.any { whileNotProcessing(it) { receivedChanges(it).isNotEmpty() } }
    }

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

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}

fun Iterable<Change>.ids(): Set<String> = mapTo(HashSet()) { it.changeId }

/** Sends this change again after a while. Its cancel() tells whether it was still going to. */
val Change.timer: TimerTask
    get() = ReflectionHelpers.getField(this, "retryTimer")
