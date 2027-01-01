package com.automattic.simplenote

import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.models.ChangeThreadWrites
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.content
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.models.isCausedByTooLongRow
import com.automattic.simplenote.models.newNoteLike
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.carryEdits
import com.simperium.android.WebSocketManager.Connection
import com.simperium.android.WebSocketManager.ConnectionListener
import com.simperium.android.WebSocketManager.ConnectionProvider
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketSchema
import com.simperium.client.Change
import com.simperium.client.Channel
import com.simperium.client.ChannelProvider
import com.simperium.client.ClientFactory
import com.simperium.client.Ghost
import com.simperium.client.GhostMissingException
import com.simperium.client.GhostStorageProvider
import com.simperium.client.RemoteChange
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider
import com.simperium.storage.StorageProvider.BucketStore
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Collections
import java.util.Timer
import java.util.TimerTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.schedule
import kotlin.concurrent.write

private val isStoringAtOnce = ThreadLocal<Boolean>()

/** Runs the saves that [action] makes on this thread, and throws an SQLiteFullException if there is no room. */
internal fun <T> storingAtOnce(action: () -> T): T {
    isStoringAtOnce.set(true)
    return try {
        action()
    } finally {
        isStoringAtOnce.remove()
    }
}

private val isSavingInOrder = ThreadLocal<Boolean>()

/** Has [save] written after the saves made this way before it. Simperium's pool writes any two in either order. */
internal fun savingInOrder(save: () -> Unit) {
    isSavingInOrder.set(true)
    try {
        save()
    } finally {
        isSavingInOrder.remove()
    }
}

/** Hands [pool] one task at a time, in the order given: the next when the last has ended, also if it threw. */
private class OneAtATime(private val pool: Executor) : Executor {
    private val waiting = ArrayDeque<Runnable>()
    private var isBusy = false

    @Synchronized
    override fun execute(task: Runnable) {
        if (isBusy) waiting.add(task) else hand(task)
    }

    private fun hand(task: Runnable) {
        // Set first, as a pool may run the task before it returns.
        isBusy = true
        try {
            pool.execute {
                try {
                    task.run()
                } finally {
                    handNext()
                }
            }
        } catch (shutDown: RejectedExecutionException) {
            isBusy = false
            throw shutDown
        }
    }

    @Synchronized
    private fun handNext() {
        isBusy = false
        val next = waiting.removeFirstOrNull() ?: return
        try {
            hand(next)
        } catch (_: RejectedExecutionException) {
            // A pool that has been shut down drops what waits for it.
            waiting.clear()
        }
    }
}

/**
 * Keeps Simperium's background writes from outliving the login they were made in. Bucket.reset, which empties a bucket
 * on logout, stops none of the threads that write to it. They would store the old account's notes again, where the
 * next account sees them. Waiting for them could block the screen for many seconds, so they go on, but write nothing.
 *
 * Each write belongs to a login, and is discarded once that login is over. Simperium writes from three places:
 * - Its pool, for Bucket.sync, Bucket.remove and downloads. A task belongs to the login it was handed over in.
 * - The socket's thread, which stores the version of a finished download and hands others to the pool. What a channel
 *   receives belongs to the login that the channel was started in, see [SocketListener].
 * - One thread for each bucket, which applies changes from the server. It lives as long as the process, and so does its
 *   queue, which can still hold the old account's changes after the next login. A marker in the queue tells it where
 *   the next login's changes start, see [SocketListener]. It doesn't wait for the download of a later login, so until
 *   that has ended, nothing of the bucket goes to it or to the server: see [Download].
 *
 * The changes made here belong to a login too. Simperium keeps them, and the timers that send them again, until the
 * server answers. Once their login is over they are not sent, and are answered here instead: see [giveUpOn].
 *
 * The app's own threads only create notes, which they can do without a login. Those are written as before.
 *
 * A write that finds no room in the store doesn't end the app:
 * - A save of [NoteWriteQueue][com.automattic.simplenote.models.NoteWriteQueue] is not sent or reported, and the queue
 *   keeps it and tries again. Until it is stored the connection stays closed, see [pauseSync].
 * - A write of what the server sent stops the bucket's later ones, so that its change version doesn't move on. The
 *   server sends it all again after the next connect.
 * - Anything else is dropped.
 */
@Singleton
class BackgroundWrites @Inject constructor() : ChangeThreadWrites {
    private class DiscardedWriteException : RuntimeException("Discarded a write from before the logout")

    private class StoreFailedException : RuntimeException("Couldn't store a note")

    /** What a thread of the pool or the socket's thread is doing, and the login it does that for. */
    private class Task(val login: Int, val isInPool: Boolean, var isFromServer: Boolean) {
        var isDownload = false

        // What [rowStores] was when the task was handed over.
        var rowStoresBefore = 0L

        // The note that the task stores for the write queue.
        var saving: Note? = null

        // The change thread of the bucket whose download this has ended.
        var finishedDownloadOf: String? = null
    }

    /** The server's answer to a change of [key] that couldn't be applied: [message] has the note as of [version]. */
    private class EntityAnswer(val asked: Rejected, val version: Int, private val message: String, val lock: Any) {
        val bucketName = asked.bucketName
        val key = asked.key

        // Nothing of it is stored.
        var isLeftOut = false

        // The synced copy that it brings, or null if it has no data.
        val ghost: Ghost? by lazy {
            val data = runCatching { JSONObject(message.substringAfter('\n')).getJSONObject("data") }.getOrNull()
            data?.let { Ghost(key, version, it) }
        }

        fun isFor(bucketName: String, key: String) = bucketName == this.bucketName && key == this.key
    }

    /**
     * A version that Simperium asked for, the changes of the note that it dropped then, the version of the synced copy
     * then, and whether the note had a row.
     */
    private class Rejected(
        val request: String,
        val bucketName: String,
        val key: String,
        var dropped: List<LocalChange>,
        val copyVersion: Int,
        val hadRow: Boolean,
    )

    /** [version] is the change version that the server's list of missed changes ends at, once that is in. */
    private class CatchUp {
        @Volatile
        var version: String? = null

        // In case Simperium skips the last one, and never stores its version.
        val until = SystemClock.elapsedRealtime() + CATCH_UP_MILLIS
    }

    /** A change made here that the server hasn't answered, and the login it was made in. */
    private class LocalChange(val change: Change, val login: Int) {
        @Volatile
        var isSent = false

        // Simperium threw it out unsent, for a change from the server that came in an earlier login.
        @Volatile
        var isDropped = false

        // As it last went to the server, and the version of the ghost then. Null if it never did in this process.
        @Volatile
        var message: String? = null

        @Volatile
        var sentAgainst = 0

        // Whether a change of its key was queued behind it that needs its answer. See [markFollowed].
        @Volatile
        var isFollowed = false

        // It was sent in an earlier process.
        @Volatile
        var isRestored = false

        // How often it has waited for its answer without being sent again.
        var waits = 0
    }

    private val revisionRequests = RevisionRequests()

    // Held by a logout, and shared by the writes. Nothing waits for another thread while it has this.
    private val lock = ReentrantReadWriteLock()

    @Volatile
    private var login = FIRST_LOGIN

    // The task that runs on this thread.
    private val currentTask = ThreadLocal<Task>()

    // The login whose changes each bucket's change thread is at, and its channel, by the name of the thread.
    private val changeLogins = ConcurrentHashMap<String, Int>()
    private val channels = ConcurrentHashMap<String, Bucket.Channel>()

    // The store of each bucket, by the bucket's name.
    private val stores = ConcurrentHashMap<String, BucketStore<*>>()

    // By the id of the change, the oldest first.
    private val localChanges = Collections.synchronizedMap(LinkedHashMap<String, LocalChange>())

    // The login in which each bucket's earlier changes were last given up on, and where Simperium keeps its changes.
    private val givenUpLogins = ConcurrentHashMap<String, Int>()

    // Those that the change from the server that this thread is at made Simperium drop, if it can't be applied.
    private val justDropped = ThreadLocal<List<LocalChange>>()

    // The change thread of each bucket, by the bucket's name on the server.
    private val changeThreads = ConcurrentHashMap<String, String>()

    // The last download of each bucket in a later login, by change thread. It stays after its end.
    private val downloads = ConcurrentHashMap<String, Download>()

    // The login that each change thread was told of, or has a marker for in its queue.
    private val markedLogins = ConcurrentHashMap<String, Int>()

    // What sends the changes that wait for an answer and that Simperium doesn't send again, see [keepUnanswered].
    private val resends = ConcurrentHashMap<LocalChange, TimerTask>()

    // How to send a command of a channel over its latest connection, by change thread.
    private val senders = ConcurrentHashMap<String, (String) -> Unit>()

    @Volatile
    private var ghostStore: GhostStorageProvider? = null

    private val laterWakeUps by lazy { Timer("held-changes", true) }

    @Volatile
    private var changeQueue: Channel.Serializer? = null

    // What a write that found no room needs.
    private var database: SQLiteDatabase? = null

    private var unwrittenRows: UnwrittenRows? = null
    private var unsentTexts: UnsentTexts? = null

    // What Simperium's merge made of a note during a download. What was typed is recorded before that, so the
    // download's own write, which can follow, has nothing to record.
    private val mergedTexts = ConcurrentHashMap<String, String>()

    // The tasks of the pool that store what the server sent, and are still to end.
    private val serverTasks = AtomicInteger()
    private var onWriteDropped: () -> Unit = {}

    // The buckets that couldn't store something the server sent, until their channel starts again.
    private val behind = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    // The buckets that were behind and have yet to get what they missed. A change made here would be sent against a
    // synced copy that lacks what the server has, which it would then add twice.
    private val catchingUp = ConcurrentHashMap<String, CatchUp>()

    // The versions that the server's answers to changes made here made, by bucket and key, each with the version the
    // change was made from. Kept until the note has a later synced copy.
    private val ownChanges = ConcurrentHashMap<Pair<String, String>, ConcurrentHashMap<Int, Int>>()

    // The notes whose synced copy a deletion from the server has taken and whose row is still to be deleted, see
    // [isDeletedByServer].
    private val deletedByServer = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    // The note whose deletion made here the server has just answered, on the thread that stores the answer.
    private val answeredDeletion = ThreadLocal<String>()

    // The synced copy that the last one from the server replaced, on the thread that stores it.
    private val replacedGhost = ThreadLocal<Pair<String, Ghost?>>()

    // By bucket, the lock that Simperium's change thread applies the server's changes under.
    private val changeLocks = ConcurrentHashMap<String, Any>()

    // When a change thread last stored each row, counted in [rowStores]. Both are written under this map's lock.
    private val rowStoredAt = HashMap<Pair<String, String>, Long>()

    @Volatile
    private var rowStores = 0L

    // What Simperium asked for as it couldn't apply a change, and has no answer yet. It outlasts a connection, as the
    // answer may not. Guarded by itself.
    private val rejected = mutableListOf<Rejected>()

    // The answer that the socket's thread passes on, and the one that a task of Simperium's pool stores.
    private val handedOver = ThreadLocal<EntityAnswer>()
    private val answering = ThreadLocal<EntityAnswer>()

    // On a change thread, the key whose synced copy it stored last.
    private val copyStored = ThreadLocal<String>()

    // On a change thread, the key of an addition that it leaves out, see [isAddOverAnEdit].
    private val addLeftOut = ThreadLocal<String>()

    @Volatile
    private var isSyncPaused = false

    @Volatile
    private var closedUntil = 0L

    // The socket that is open now, if any.
    @Volatile
    private var connection: Connection? = null

    // Who asked for a socket while there is none to have, and has yet to be told.
    private val refused = AtomicReference<ConnectionListener?>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val answerRefused = Runnable { refused.getAndSet(null)?.onDisconnect(null) }

    private val isClosedForRoom: Boolean
        get() = isSyncPaused || SystemClock.elapsedRealtime() < closedUntil

    /**
     * A download in a login after the one that the channel was first started in. Simperium waits for the end of a
     * download only before a change thread's first run, and that thread lives as long as the process. So until [end],
     * the server's changes wait here, and the channel's aren't sent. The download would store an older version over
     * another device's change, or over text typed since the server accepted a change that it hasn't answered.
     *
     * The socket's thread and the pool take the lock on this, and wait for Simperium's lock on the changes while they
     * have it. So the main thread, a logout and a thread that has Simperium's lock must not take it.
     */
    private class Download(val login: Int, previous: Download?) {
        // Read without the lock.
        @Volatile
        var isOver = false
            private set

        // If the connection was lost, what the download brings when it starts again lacks only what was deleted.
        private val earlierRemovals: List<JSONObject> =
            previous?.takeIf { it.login == login && !it.isOver }?.removals().orEmpty()

        private val changes = ConcurrentLinkedQueue<JSONObject>()

        private fun removals() = earlierRemovals +
            changes.filter { it.optString(RemoteChange.OPERATION_KEY) == RemoteChange.OPERATION_REMOVE }

        /** Whether the changes in [content] are kept until the end. */
        @Synchronized
        fun hold(content: String): Boolean {
            if (isOver) return false

            val received = try {
                JSONArray(content)
            } catch (_: JSONException) {
                return false
            }

            for (index in 0 until received.length()) received.optJSONObject(index)?.let(changes::add)
            return true
        }

        /**
         * Hands [deliver] all that has waited, behind [marker], in one go. The download is at [version], which the
         * changes from an earlier connection must not set back.
         */
        @Synchronized
        fun end(version: String, marker: () -> JSONObject?, deliver: (List<JSONObject>) -> Unit) {
            if (isOver) return
            isOver = true
            earlierRemovals.forEach { it.put(RemoteChange.CHANGE_VERSION_KEY, version) }
            val waiting = listOfNotNull(marker()) + earlierRemovals + changes
            if (waiting.isNotEmpty()) deliver(waiting)
        }
    }

    // Only once Simperium is done with the end of the download: a change thread that runs before that ends at once.
    private fun endDownload(task: Task) {
        val thread = task.finishedDownloadOf ?: return
        val download = downloads[thread]?.takeIf { it.login == login } ?: return
        val channel = channels[thread] as? Channel ?: return

        download.end(channel.bucket.changeVersion, { unsentMarker(thread, download.login) }) {
            receive(thread, it)
            wakeAgainLater(thread, download)
        }
    }

    /**
     * Whether the server can still answer [change], which Simperium has completed with nothing left to send, as after a
     * change was taken back. It stays in Simperium's list of sent changes then, and is sent again as it was. The server
     * answers that in every case: it applies the change if it never got it, or calls it a duplicate after its answer to
     * the first one. Not once the ghost has moved on without an answer, as the server would merge the old change into
     * what another device has written since: see [resend]. That is decided there and not here, as a change that is
     * taken back can still be waiting for Simperium's lock to be queued.
     */
    private fun keepUnanswered(change: Change): Boolean {
        val localChange = localChanges[change.changeId]?.takeIf { it.login == login } ?: return false

        if (localChange.message == null && localChange.isRestored && change.operation == Change.OPERATION_REMOVE) {
            // All there is to a delete is stored with the queue.
            val delete = JSONObject()
                .put(RemoteChange.ID_KEY, change.key)
                .put(Change.CHANGE_ID_KEY, change.changeId)
                .put(RemoteChange.OPERATION_KEY, Change.OPERATION_REMOVE)
            localChange.message = "$CHANGE_COMMAND$delete"
            localChange.sentAgainst = ghostVersion(change)
        }

        val isKept = localChange.message != null || localChange.isRestored

        if (isKept) {
            resends.getOrPut(localChange) {
                laterWakeUps.schedule(RESEND_MILLIS, RESEND_MILLIS) { resend(localChange) }
            }
        }

        return isKept
    }

    // What Simperium does every five seconds with a change that has no answer.
    private fun resend(localChange: LocalChange) {
        val change = localChange.change
        val thread = CHANGE_THREAD_PREFIX + change.bucketName

        if (localChanges[change.changeId] !== localChange || localChange.login != login) {
            resends.remove(localChange)?.cancel()
            return
        }

        val channel = channels[thread] as? Channel
        if (channel == null || !channel.isStarted || !channel.isConnected) return

        val message = localChange.message
        val isUnmoved = message != null && ghostVersion(change) == localChange.sentAgainst
        // Once the ghost has moved, a copy that is still on its way can be answered yet. A change that waits behind
        // this one needs that answer, to be compared with what the server has made of the two.
        val isGivenUp = when {
            isUnmoved -> false
            message != null && !localChange.isFollowed -> true
            else -> ++localChange.waits >= WAITS_FOR_ANSWER
        }

        if (isGivenUp) {
            resends.remove(localChange)?.cancel()
            giveUpOn(change)
            // Its thread can miss that, just as it goes to wait.
            laterWakeUps.schedule(WAKE_AGAIN_MILLIS) { receive(thread, emptyList()) }
        } else if (isUnmoved && message != null) {
            senders[thread]?.invoke(message)
        }
    }

    private fun ghostVersion(change: Change): Int = ghostVersion(change.bucketName, change.key)

    // Only the number: a synced copy can be too long to read.
    private fun ghostVersion(bucketName: String, key: String): Int {
        val channel = channels[CHANGE_THREAD_PREFIX + bucketName] as? Channel

        return try {
            ghostStore?.getGhostVersion(channel?.bucket, key) ?: 0
        } catch (_: GhostMissingException) {
            0
        }
    }

    /** Does at once what the timers of the changes that wait for an answer do. */
    @VisibleForTesting
    fun resendUnanswered() = resends.keys.toList().forEach(::resend)

    // The change thread misses what arrives just as it goes to wait, and the end of the download has only just woken
    // it. Nothing tells whether it did, so it gets an empty message a little later. Not once the channel has started
    // again: it could then send its changes before it has those that it missed.
    private fun wakeAgainLater(thread: String, download: Download) {
        laterWakeUps.schedule(WAKE_AGAIN_MILLIS) {
            if (downloads[thread] === download) receive(thread, emptyList())
        }
    }

    /** The marker that [thread] has yet to get for [startLogin], if any. */
    private fun unsentMarker(thread: String, startLogin: Int): JSONObject? =
        if (markedLogins.put(thread, startLogin) == startLogin) null else startOfLogin(startLogin)

    // Not through the socket's listener, which fails once that connection is gone.
    private fun receive(thread: String, changes: List<JSONObject>) {
        (channels[thread] as? Channel)?.receiveMessage("$CHANGE_COMMAND${JSONArray(changes)}")
    }

    /** Whether a logout is emptying the buckets. */
    val isDiscarding: Boolean
        get() = lock.isWriteLocked

    /** Runs [reset], which empties the buckets, and discards every write of the login that ends with it. */
    fun discardDuring(reset: () -> Unit) = lock.write {
        try {
            reset()
        } finally {
            login++
            behind.clear()
            catchingUp.clear()
            ownChanges.clear()
            synchronized(rejected) { rejected.clear() }
            unwrittenRows?.clear()
            unsentTexts?.clear()
            mergedTexts.clear()
            deletedByServer.clear()
            closedUntil = 0
            // None is sent again now, and they hold the text of the account that is gone.
            synchronized(localChanges) { localChanges.values.forEach { it.message = null } }
        }
    }

    // Only while what was missed comes in again. An answer that can't be applied is downloaded at once, and then the
    // synced copy can have another device's change that the note doesn't.
    override fun sourceOfOwnChange(bucket: Bucket<Note>, key: String, version: Int): Int? =
        ownChanges[bucket.name to key]?.get(version)?.takeIf { catchingUp.containsKey(bucket.name) }

    // Before Simperium takes the change off its list, and then tries to store what it made.
    private fun noteAnswers(bucketName: String, command: String) {
        if (synchronized(localChanges) { localChanges.isEmpty() }) return
        val answers = try {
            JSONArray(command.removePrefix(CHANGE_COMMAND))
        } catch (_: JSONException) {
            return
        }

        for (index in 0 until answers.length()) {
            val answer = answers.optJSONObject(index)?.takeUnless { it.has(RemoteChange.ERROR_KEY) } ?: continue
            val id = answer.optJSONArray(RemoteChange.CHANGE_IDS_KEY)?.optString(0) ?: continue
            if (!answer.has(RemoteChange.END_VERSION_KEY)) continue
            val localChange = localChanges[id] ?: continue

            ownChanges.getOrPut(bucketName to answer.optString(RemoteChange.ID_KEY)) { ConcurrentHashMap() }[
                answer.optInt(RemoteChange.END_VERSION_KEY)
            ] = localChange.sentAgainst
        }
    }

    override fun isDeletedByServer(key: String): Boolean = key in deletedByServer

    // Without room the note stays with the caller's own save, which follows.
    override fun store(bucket: Bucket<Note>, note: Note) {
        @Suppress("UNCHECKED_CAST")
        val store = stores[bucket.name] as BucketStore<Note>? ?: return
        writeUnlessLoggedOut({ endLocalChange(note) }) {
            // Without room for this either, the server's text must not replace what the note has here.
            storedFromServer(bucket.name) {
                // Before the row, as in [saveQueued].
                if (note.isNew) ensureGhost(note)
                store.save(note, note.simperiumKey, note.diffableValue.toString(), bucket.schema.indexesFor(note))
            }
        }
    }

    // What the server sends would otherwise be merged into a stored copy that lacks the failed saves. Simperium tries
    // to connect again once it is told that it has no socket, and gets one once this is over.
    override fun pauseSync(isPaused: Boolean) {
        val wasPaused = isSyncPaused
        isSyncPaused = isPaused

        if (isPaused && !wasPaused) {
            connection?.close()
        } else if (!isPaused && refused.get() != null) {
            mainHandler.post(answerRefused)
        }
    }

    // Told at once, Simperium asks again every three seconds, and goes on with that once the app has stopped its
    // buckets. Told late, it doesn't by then.
    private fun refuse(listener: ConnectionListener) {
        mainHandler.removeCallbacks(answerRefused)
        refused.set(listener)
        mainHandler.postDelayed(answerRefused, REFUSED_MILLIS)
    }

    // Simperium doesn't ask for a socket while it waits for one, and a channel that starts would never get it.
    private fun answerRefusedNow() {
        if (refused.get() == null) return
        mainHandler.removeCallbacks(answerRefused)
        answerRefused.run()
    }

    override fun sendAgainIfUnanswered(bucket: Bucket<Note>, key: String) {
        // For an earlier login's change thread this would take the place of a change of the current one.
        if (outdatedChangeThread() != null) return

        if (localChangesOf(bucket.name).any { it.change.key == key && it.login == login && it.isSent }) {
            channels[CHANGE_THREAD_PREFIX + bucket.name]?.queueLocalChange(key)
        }
    }

    /**
     * [client] with a pool, stores and channels that take part in this. Its sockets and queue have to be too.
     * [database] is where it stores, and [onWriteDropped] tells the user of a change that there was no room for.
     */
    fun guard(
        client: ClientFactory,
        database: SQLiteDatabase? = null,
        onWriteDropped: () -> Unit = {},
    ): ClientFactory {
        this.database = database
        unwrittenRows = database?.let(::UnwrittenRows)
        unsentTexts = database?.let(::UnsentTexts)
        this.onWriteDropped = onWriteDropped

        return object : ClientFactory by client {
            override fun buildExecutor(): Executor = guard(client.buildExecutor())

            override fun buildStorageProvider(): StorageProvider = guard(client.buildStorageProvider())

            override fun buildGhostStorageProvider(): GhostStorageProvider = guard(client.buildGhostStorageProvider())

            override fun buildChannelProvider(appId: String?): ChannelProvider =
                guard(client.buildChannelProvider(appId))
        }
    }

    /** [sockets] whose messages take part in this. */
    fun guardSockets(sockets: ConnectionProvider): ConnectionProvider {
        // They outlast a socket, and so does a marker in the queue of a channel.
        val firstLogins = ConcurrentHashMap<String, Int>()
        val answeredLogins = ConcurrentHashMap<String, Int>()
        return ConnectionProvider { listener ->
            if (isClosedForRoom) {
                refuse(listener)
            } else {
                sockets.connect(SocketListener(listener, firstLogins, answeredLogins))
            }
        }
    }

    /** [queue], which stores the changes made here, and is told about each. Simperium has its lock on them then. */
    fun guardQueue(queue: Channel.Serializer): Channel.Serializer = object : Channel.Serializer by queue {
        // After the process was gone. A logout has deleted what was left of its login.
        override fun restore(bucket: Bucket<*>?): Channel.SerializedQueue = queue.restore(bucket).also { restored ->
            (restored.pending.values + restored.queued).forEach { localChanges[it.changeId] = LocalChange(it, login) }
            restored.pending.values.forEach {
                localChanges[it.changeId]?.run {
                    isSent = true
                    isRestored = true
                }
            }
        }

        override fun onQueueChange(change: Change) {
            val localChange = LocalChange(change, threadLogin() ?: login)
            endIfLoggedOut()

            // The next login's first change doesn't have to wait for the answer to an old one of the same key.
            if (localChange.login == login && (givenUpLogins[change.bucketName] ?: FIRST_LOGIN) != login) {
                giveUpOnEarlierChanges(change.bucketName)
            }

            markFollowed(change)
            localChanges[change.changeId] = localChange
            writeUnlessLoggedOut({ endTask(change) }) { keepingGoing { queue.onQueueChange(change) } }
        }

        // Also when a newer change takes its place.
        override fun onDequeueChange(change: Change) {
            endIfLoggedOut()
            // Not when the server refused it, which has nothing to do with the changes that wait.
            if (!change.isAcknowledged) noteTakenUp(change)
            // Simperium found nothing to send. On a retry it then leaves the change in its sent ones, where only an
            // answer removes it. While one can come it stays there, and stored.
            val isNothingToSend = change.isComplete && !change.isAcknowledged
            if (isNothingToSend && keepUnanswered(change)) return

            forget(change)
            keepingGoing { queue.onDequeueChange(change) }
            if (isNothingToSend) giveUpOn(change)
        }

        override fun onSendChange(change: Change) {
            noteTakenUp(change)

            if (isOld(change)) {
                // The socket has kept it back.
                giveUpOn(change)
            } else {
                localChanges[change.changeId]?.isSent = true
                keepingGoing { queue.onSendChange(change) }
            }
        }

        override fun onAcknowledgeChange(change: Change) {
            if (isOld(change)) {
                // If the server refused it, Simperium would queue it again in place of a new one of the same key. It
                // does so only once.
                change.incrementRetryCount()
            }

            if (change.operation == Change.OPERATION_REMOVE) answeredDeletion.set(change.key)
            forget(change)
            // A row that stays is sent again after a restart, and the server knows it has it.
            keepingGoing { queue.onAcknowledgeChange(change) }
        }
    }.also { changeQueue = queue }

    internal fun guard(executor: Executor): Executor {
        val inOrder = OneAtATime(executor)
        return Executor { runnable -> runGuarded(forHandedOver(runnable), executor, inOrder) }
    }

    // What is submitted while the socket's thread passes an answer on stores it: its own task, and during a download
    // the download's too.
    private fun forHandedOver(task: Runnable): Runnable {
        val answer = handedOver.get() ?: return task

        return Runnable { synchronized(answer.lock) { store(answer, task) } }
    }

    /**
     * Runs Simperium's [task] for [answer] under the lock that the change thread applies changes under, so the synced
     * copy and row stay as they are from the comparison to the last write. An answer that has nothing to bring is left
     * out, and what waited to be sent of the note goes back to be sent.
     */
    private fun store(answer: EntityAnswer, task: Runnable) {
        val channel = channels[CHANGE_THREAD_PREFIX + answer.bucketName] as? Channel
        // Looked at before the task, which can put back the row of a note that was deleted here.
        val isMadeAgain = isMadeAgain(answer.asked)
        answer.isLeftOut = isOvertaken(answer, channel)

        // A download counts what its task was given, so that runs too, and writes nothing.
        if (!answer.isLeftOut || channel?.haveCompleteIndex() == false) {
            answering.set(answer)
            try {
                task.run()
            } finally {
                answering.remove()
            }
        }

        queueAgain(answer.asked, isMadeAgain)
    }

    // Behind the synced copy, or at its version with a row that only the task could take something from. A row that a
    // process left behind its copy takes the answer.
    private fun isOvertaken(answer: EntityAnswer, channel: Channel?): Boolean {
        val synced = ghostVersion(answer.bucketName, answer.key)
        if (answer.version != synced) return answer.version < synced

        val isDeleted = answer.asked.dropped.lastOrNull()?.change?.isRemoveOperation == true

        return isDeleted || entity(channel, answer.key) != null &&
            unwrittenRows?.get(answer.bucketName, answer.key) != synced
    }

    private fun entity(channel: Channel?, key: String): Syncable? = try {
        channel?.bucket?.get(key)
    } catch (_: BucketObjectMissingException) {
        null
    }

    // A row that wasn't there then, or a synced copy that counts from the start again.
    private fun isMadeAgain(asked: Rejected): Boolean =
        !asked.hadRow && hasRow(asked.bucketName, asked.key) ||
            ghostVersion(asked.bucketName, asked.key) < asked.copyVersion

    /**
     * Puts back what Simperium took off its queue when it couldn't apply the change that [asked] is for, as far as
     * there is still something to send. A deletion made since goes out by itself, with nothing after it, and one that
     * was dropped isn't for a note that [isMadeAgain] under its key.
     */
    private fun queueAgain(asked: Rejected, isMadeAgain: Boolean) {
        val bucketName = asked.bucketName
        val key = asked.key
        val channel = channels[CHANGE_THREAD_PREFIX + bucketName] as? Channel ?: return
        // What was sent is still in Simperium's list of those, and is answered.
        val unsent = asked.dropped.filter { !it.isSent && it.login == login }
        val isDeletion = unsent.lastOrNull()?.change?.isRemoveOperation == true
        val isDeletionWaiting = localChangesOf(bucketName).any {
            it.change.key == key && it.login == login && it.change.isRemoveOperation && it !in unsent
        }
        val entity = entity(channel, key)
        // A note without a row has been deleted since, or can't be read. What was dropped stays stored then.
        if (!isDeletion && !isDeletionWaiting && entity == null) return

        unsent.forEach {
            forget(it.change)
            keepingGoing { changeQueue?.onDequeueChange(it.change) }
        }

        if (isDeletionWaiting || isDeletion && isMadeAgain) return
        if (isDeletion) {
            channel.queueLocalDeletion(DeletedEntity(key))
        } else if (unsent.isNotEmpty() || entity?.isModified == true) {
            channel.queueLocalChange(key)
        }
    }

    // Of a note that is gone there is nothing to put back.
    private fun forgetRejected(bucketName: String, key: String) = synchronized(rejected) {
        rejected.filter { it.bucketName == bucketName && it.key == key }.forEach { it.dropped = emptyList() }
    }

    override fun answerBeingStored(bucket: Bucket<Note>, key: String): Ghost? =
        answering.get()?.takeIf { !it.isLeftOut && it.isFor(bucket.name, key) }?.ghost

    private fun isLeftOut(bucketName: String, key: String): Boolean =
        answering.get()?.let { it.isLeftOut && it.isFor(bucketName, key) } == true

    private fun runGuarded(runnable: Runnable, executor: Executor, inOrder: Executor) {
        // What a task hands over belongs to the task's login.
        val task = Task(threadLogin() ?: login, isInPool = true, isFromServer = isServerWrite())
        task.rowStoresBefore = rowStores
        val isAtOnce = isStoringAtOnce.get() == true
        val pool = if (isSavingInOrder.get() == true) inOrder else executor
        val isFromServer = task.isFromServer
        if (isFromServer) serverTasks.incrementAndGet()
        val run = Runnable {
            // What an earlier task on this thread replaced must not go back over what has been stored since.
            replacedGhost.remove()
            try {
                runAs(task) { runnable.run() }
                endDownload(task)
            } catch (_: DiscardedWriteException) {
                // Simperium's task has released its lock on the note.
            } catch (_: StoreFailedException) {
                // As above. The write queue has been told, or else who waits for it here.
                if (isAtOnce) throw SQLiteFullException("No room for the save")
            } finally {
                if (isFromServer && serverTasks.decrementAndGet() == 0) keepInNotes(task.login)
            }
        }

        if (isAtOnce) run.run() else pool.execute(run)
    }

    internal fun <T : Syncable> guard(store: BucketStore<T>, name: String = ""): BucketStore<T> =
        object : BucketStore<T> by store {
            // Thrown as newer Android does, Bucket.get calls a note too long to read missing, which its callers and the
            // indexer cope with.
            override fun get(key: String?): T = try {
                store.get(key)
            } catch (exception: RuntimeException) {
                if (exception is SQLiteBlobTooBigException || !exception.isCausedByTooLongRow()) throw exception
                throw SQLiteBlobTooBigException(exception.message).apply { initCause(exception) }
            }

            override fun save(note: T, key: String?, json: String?, indexes: List<BucketSchema.Index>?) =
                writeUnlessLoggedOut({ endLocalChange(note) }) {
                    val save = { store.save(note, key, json, indexes) }

                    when {
                        // Without a task it is Simperium merging a server's change into the queue's copy of a note that
                        // has no row, which it keeps.
                        note is Note && note.isFromWriteQueue && (currentTask.get() != null || !isServerWrite()) ->
                            saveQueued(name, note, save)
                        isServerWrite() -> {
                            val write = {
                                if (note is Note) keepUnsentBeforeRow(note)
                                storeRow(note.bucket, key.orEmpty(), save)
                            }
                            if (!storedFromServer(name, write)) restoreGhost(note.bucket, key)
                        }
                        !wroteWithRoom(save) -> {
                            onWriteDropped()
                            // So that nothing is sent or reported.
                            throw StoreFailedException()
                        }
                    }
                }

            override fun delete(note: T) = writeUnlessLoggedOut({ endLocalChange(note) }) {
                val delete = { store.delete(note) }
                var isKept = false

                // Without a message: Simperium has the deletion queued by now, so it can't be said to be undone.
                if (isServerWrite()) {
                    // Simperium's change thread goes on meanwhile, and can have added the same key again.
                    storedFromServer(name) {
                        synchronized(rowStoredAt) {
                            isKept = isStoredSinceHandedOver(name, note.simperiumKey)
                            if (!isKept) delete()
                        }
                    }
                } else if (!wroteWithRoom(delete) && note is Note && hasRow(name, note.simperiumKey)) {
                    // The row is deleted before its indexes, which alone can find no room.
                    note.onDeleteFailed()
                }
                // The mark was for this row. One that a later save writes is read, and so is one that stays for lack
                // of room. A row that was added again can have the mark of a later delete.
                if (note is Note && !isKept) deletedByServer.remove(note.simperiumKey)
            }
        }

    /**
     * Whether [ghost] is of a note added again that has an edit still to be sent, which the note as it was made would
     * replace. A deletion takes the synced copy with it, so a note made again after one is not this. Simperium stores
     * version 0 of an added note, then version 1, then the row.
     */
    private fun isAddOverAnEdit(bucket: Bucket<*>?, ghost: Ghost): Boolean {
        val name = bucket?.name.orEmpty()
        val key = ghost.simperiumKey
        if (!isChangeThreadOf(name)) return false
        if (ghost.version == 1 && addLeftOut.get() == key) return true

        addLeftOut.remove()
        val channel = channels[CHANGE_THREAD_PREFIX + name] as? Channel
        val isOverAnEdit = ghost.version == 0 && ghostVersion(name, key) > 0 && entity(channel, key)?.isModified == true
        if (isOverAnEdit) addLeftOut.set(key)

        return isOverAnEdit
    }

    private fun storeRow(bucket: Bucket<*>?, key: String, save: () -> Unit) {
        val name = bucket?.name.orEmpty()
        if (isLeftOut(name, key)) return
        if (isChangeThreadOf(name) && addLeftOut.get() == key) return addLeftOut.remove()

        val answer = answering.get()?.takeIf { it.isFor(name, key) }
        val write = {
            if (answer != null || isChangeThreadOf(name)) {
                inOneCommit({ unwrittenRows?.remove(name, key) }, save)
            } else {
                save()
            }
        }
        if (isChangeThreadOf(name)) {
            synchronized(rowStoredAt) {
                write()
                rowStoredAt[name to key] = ++rowStores
                // A note that was deleted is back.
                if (name == Note.BUCKET_NAME) deletedByServer.remove(key)
            }
        } else {
            write()
        }
        if (copyStored.get() == key) copyStored.remove()
        answer?.let { storeCopyOfMergedRow(bucket, it) }
    }

    private fun isStoredSinceHandedOver(bucketName: String, key: String): Boolean {
        val before = currentTask.get()?.rowStoresBefore ?: return false
        return (rowStoredAt[bucketName to key] ?: 0) > before
    }

    private val notesChannel: Channel?
        get() = channels[CHANGE_THREAD_PREFIX + Note.BUCKET_NAME] as? Channel

    // Whether this thread stores a part of a download of the notes.
    private fun isStoringDownload(): Boolean = currentTask.get()?.let { it.isInPool && it.isFromServer } == true &&
        notesChannel?.haveCompleteIndex() == false

    // A save can have come in since the synced copy was stored. A row that is written without one is Simperium's merge,
    // which can have read the note before the download stored the new synced copy, and write it after.
    private fun keepUnsentBeforeRow(note: Note) {
        val key = note.simperiumKey
        val replaced = replacedGhost.get()?.takeIf { it.first == key }

        if (replaced != null) {
            // Not the note's own version, as Simperium builds some without one.
            replaced.second?.takeIf { it.version != ghostVersion(Note.BUCKET_NAME, key) }
                ?.let { keepUnsentText(key, it) }
        } else if (isStoringDownload()) {
            val synced = runCatching { ghostStore?.getGhost(notesChannel?.bucket, key) }.getOrNull() ?: return
            // Against a newer copy than the row was made from, the server's own old text would look typed here.
            if (synced.version < note.syncedVersion) keepUnsentText(key, synced)
            if (note.content != synced.content) mergedTexts[key] = note.content
        }
    }

    // Records the text that the note has beyond [synced], which a download is about to replace.
    private fun keepUnsentText(key: String, synced: Ghost) {
        if (!isStoringDownload()) return
        val channel = notesChannel ?: return

        @Suppress("UNCHECKED_CAST")
        val notes = channel.bucket as Bucket<Note>
        val note = notes.getUnstored(key) ?: entity(channel, key) as Note? ?: return
        // Made anew at each first start, and never synced.
        if (key == NotesActivityStreams.WELCOME_NOTE_KEY && synced.version == 0) return

        if (note.content.isNotBlank() && note.content != synced.content && note.content != mergedTexts[key]) {
            // Only what a copy takes over, as the rest has the content once more.
            val properties = JSONObject()
                .put(Note.TAGS_PROPERTY, note.diffableValue.opt(Note.TAGS_PROPERTY))
                .put(Note.SYSTEM_TAGS_PROPERTY, note.diffableValue.opt(Note.SYSTEM_TAGS_PROPERTY))
            unsentTexts?.add(Unsent(notes.user.email, key, note.content, synced.content, properties.toString()))
        }
    }

    // Once a download has ended and nothing of it is still to be stored: each recorded text that the note doesn't have
    // now goes into a note of its own.
    private fun keepInNotes(taskLogin: Int) {
        val texts = unsentTexts ?: return
        val channel = notesChannel?.takeIf { it.haveCompleteIndex() } ?: return

        // Not while this thread holds the lock of a logout.
        synchronized(texts) {
            try {
                runAs(Task(taskLogin, isInPool = true, isFromServer = false)) {
                    texts.ids().forEach { id -> texts.read(id)?.let { keepOrLeave(channel, it) } }
                }
            } catch (_: DiscardedWriteException) {
                // A logout has removed the records.
            }
        }
    }

    // One that fails stays, and neither ends the task nor holds up the others.
    private fun keepOrLeave(channel: Channel, unsent: Unsent) {
        try {
            keepInNote(channel, unsent)
        } catch (exception: SQLiteException) {
            Log.w("BackgroundWrites", "Couldn't keep an unsent text", exception)
        } catch (exception: JSONException) {
            Log.w("BackgroundWrites", "Couldn't keep an unsent text", exception)
        }
    }

    private fun keepInNote(channel: Channel, unsent: Unsent) {
        @Suppress("UNCHECKED_CAST")
        val notes = channel.bucket as Bucket<Note>
        var copyKey: String? = null

        writeUnlessLoggedOut {
            if (unsent.account != notes.user.email) return@writeUnlessLoggedOut
            val now = (notes.getUnstored(unsent.key) ?: entity(channel, unsent.key) as Note?)?.content
            if (now != null && carryEdits(unsent.base, unsent.text, now) == now) return@writeUnlessLoggedOut

            // The same for the same text, so that no second one is made after a process died here.
            val name = "${unsent.key}/${unsent.base}/${unsent.text}"
            val key = UUID.nameUUIDFromBytes(name.toByteArray()).toString().replace("-", "")
            copyKey = key
            if (!hasRow(Note.BUCKET_NAME, key)) {
                val note = notes.schema.build(unsent.key, JSONObject(unsent.note))
                storeNewNote(notes, notes.newNoteLike(note, unsent.text, key))
            }
        }

        // Not under the lock of a logout, as these wait for Simperium's lock.
        copyKey?.let {
            // Without room the record stays.
            if (!hasRow(Note.BUCKET_NAME, it)) return
            if (ghostVersion(Note.BUCKET_NAME, it) == 0) channel.queueLocalChange(it)
            notes.notifyOnNetworkChangeListeners(Bucket.ChangeType.INSERT, it)
        }
        // A late merge can leave the row with more than the synced copy, and nothing queued.
        if ((entity(channel, unsent.key) as Note?)?.isModified == true) channel.queueLocalChange(unsent.key)
        unsentTexts?.remove(unsent)
    }

    private fun storeNewNote(notes: Bucket<Note>, note: Note) {
        @Suppress("UNCHECKED_CAST")
        val store = stores[notes.name] as BucketStore<Note>? ?: return
        val json = note.diffableValue.toString()
        wroteWithRoom {
            ensureGhost(note)
            store.save(note, note.simperiumKey, json, notes.schema.indexesFor(note))
        }
    }

    // Writes [record] in the commit of [write], so that it costs no flush of its own. If the two can't be written
    // together, [write] goes alone, and then [record], which only logs a failure.
    private fun inOneCommit(record: () -> Unit, write: () -> Unit) {
        val database = database ?: return write()
        val wasInTransaction = database.inTransaction()

        try {
            database.beginTransaction()
            try {
                write()
                record()
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        } catch (_: SQLiteException) {
            // Simperium's indexing can have left a level of its own open, and the second try would end inside it.
            if (!wasInTransaction) endTransactions()
            write()
            record()
        }
    }

    private fun isChangeThreadOf(bucketName: String) = Thread.currentThread().name == CHANGE_THREAD_PREFIX + bucketName

    // Simperium merges an answer into a row with an edit and stores only the row. Without the synced copy too, the next
    // answer would merge the same changes into it again. It goes after the row, as a copy that is ahead of its row
    // would make the next send undo them.
    private fun storeCopyOfMergedRow(bucket: Bucket<*>?, answer: EntityAnswer) {
        if (ghostVersion(answer.bucketName, answer.key) >= answer.version) return
        val ghost = answer.ghost ?: return

        // Without room the copy stays behind, as Simperium leaves it.
        if (!wroteWithRoom { ghostStore?.saveGhost(bucket, ghost) }) return
        ownChanges[answer.bucketName to answer.key]?.keys?.removeAll { it < ghost.version }
    }

    private fun saveQueued(bucketName: String, note: Note, save: () -> Unit) {
        currentTask.get()?.apply {
            saving = note
            // The change thread saves some notes itself. A delete that waited for one is still the app's own, and
            // must not be left out, as the server's writes are without room.
            isFromServer = false
        }
        // Simperium inserts a new row with a call that only logs a failure.
        val isInsert = !hasRow(bucketName, note.simperiumKey)

        reportingFailure(note) {
            // Before the row, so that there is never a row without one: such a note is never sent.
            if (note.isNew) ensureGhost(note)
            save()
        }

        if (isInsert && !hasRow(bucketName, note.simperiumKey) && note.onStoreFailed()) {
            throw StoreFailedException()
        }
    }

    // Before the synced copy goes, so that no read finds the row with neither. The row is deleted on another thread,
    // and can be gone by now.
    private fun markDeletedByServer(key: String) {
        deletedByServer.add(key)
        if (runCatching { !hasRow(Note.BUCKET_NAME, key) }.getOrDefault(false)) deletedByServer.remove(key)
    }

    private fun hasRow(bucketName: String, key: String): Boolean {
        val database = database ?: return true
        val query = "SELECT 1 FROM objects WHERE bucket = ? AND key = ?"
        return database.rawQuery(query, arrayOf(bucketName, key)).use { it.moveToFirst() }
    }

    // Without one, a change to the note is never sent. There is none if there was no room when the note was created.
    private fun ensureGhost(note: Note) {
        try {
            ghostStore?.getGhost(note.bucket, note.simperiumKey)
        } catch (_: GhostMissingException) {
            ghostStore?.saveGhost(note.bucket, Ghost(note.simperiumKey, 0, JSONObject()))
        }
    }

    // A synced copy that is ahead of its row would make the next send undo what the other device did.
    private fun restoreGhost(bucket: Bucket<*>?, key: String?) {
        val (replacedKey, ghost) = replacedGhost.get() ?: return
        replacedGhost.remove()
        if (replacedKey != key) return

        wroteWithRoom {
            val ghosts = ghostStore ?: return@wroteWithRoom
            if (ghost == null) ghosts.deleteGhost(bucket, key) else ghosts.saveGhost(bucket, ghost)
        }
        // The copy isn't ahead of the row any more.
        unwrittenRows?.remove(bucket?.name.orEmpty(), key.orEmpty())
    }

    internal fun guard(ghosts: GhostStorageProvider): GhostStorageProvider = object : GhostStorageProvider by ghosts {
        // A task that stores a ghost first has downloaded the note. The channel counts these tasks, and after the next
        // login waits for every one before it syncs, so it must end normally, also when the logout comes halfway.
        override fun saveGhost(bucket: Bucket<*>?, ghost: Ghost?) {
            currentTask.get()?.isDownload = true
            if (ghost != null) noteApplied(ghost)
            writeUnlessLoggedOut {
                if (ghost != null && isAddOverAnEdit(bucket, ghost)) return@writeUnlessLoggedOut

                // Version 0 is that of a new entity, which is created here.
                if (ghost != null && ghost.version > 0 && isServerWrite()) {
                    val replaced = try {
                        ghosts.getGhost(bucket, ghost.simperiumKey)
                    } catch (_: GhostMissingException) {
                        null
                    }
                    replacedGhost.set(ghost.simperiumKey to replaced)
                    val name = bucket?.name.orEmpty()
                    if (isLeftOut(name, ghost.simperiumKey)) return@writeUnlessLoggedOut

                    val save = {
                        if (name == Note.BUCKET_NAME && replaced != null && replaced.version != ghost.version) {
                            keepUnsentText(ghost.simperiumKey, replaced)
                        }
                        ghosts.saveGhost(bucket, ghost)
                    }
                    if (storedFromServer(name) { inOneCommit({ noteUnwrittenRow(name, ghost) }, save) }) {
                        // An earlier one can't arrive again.
                        ownChanges[name to ghost.simperiumKey]?.keys?.removeAll { it < ghost.version }
                    }
                } else if (!wroteWithRoom { ghosts.saveGhost(bucket, ghost) } && isNewHere(ghost)) {
                    // Only a note is kept and saved again without room. For the rest the caller has to know.
                    if (bucket?.name != Note.BUCKET_NAME) {
                        onWriteDropped()
                        throw SQLiteFullException("No room for a new ${bucket?.name}")
                    }
                }
            }
        }

        // A change thread or an answer writes a copy and then its row, and the mark shows that the row hasn't got
        // there. An answer to a change of ours has no row to write, as the row has what was sent.
        private fun noteUnwrittenRow(bucketName: String, ghost: Ghost) {
            val key = ghost.simperiumKey
            val isChangeThread = isChangeThreadOf(bucketName)
            if (!isChangeThread && answering.get()?.isFor(bucketName, key) != true) return

            if (isChangeThread) copyStored.set(key)
            if (isChangeThread && ownChanges[bucketName to key]?.containsKey(ghost.version) == true) {
                unwrittenRows?.remove(bucketName, key)
            } else {
                unwrittenRows?.set(bucketName, key, ghost.version)
            }
        }

        override fun deleteGhost(bucket: Bucket<*>?, key: String?) {
            if (bucket?.name == Note.BUCKET_NAME && key != null && isServerWrite()) {
                // The answer to a deletion made here has no row to delete.
                if (answeredDeletion.get() != key) markDeletedByServer(key)
                answeredDeletion.remove()
            }
            if (key != null) {
                noteDropped(key)
                // A note made again under this key counts its versions from the start.
                ownChanges.remove(bucket?.name.orEmpty() to key)
                forgetRejected(bucket?.name.orEmpty(), key.orEmpty())
                unwrittenRows?.remove(bucket?.name.orEmpty(), key.orEmpty())
            }
            writeUnlessLoggedOut {
                val delete = { ghosts.deleteGhost(bucket, key) }
                if (isServerWrite()) storedFromServer(bucket?.name, delete) else wroteWithRoom(delete)
            }
        }

        // The last of them stores the version it downloaded. The next login would then download only later changes.
        override fun setChangeVersion(bucket: Bucket<*>?, version: String?) {
            currentTask.get()?.isDownload = true
            writeUnlessLoggedOut {
                if (storedFromServer(bucket?.name) { ghosts.setChangeVersion(bucket, version) }) {
                    // Without a list of missed changes this is the end of a download, which has it all.
                    val name = bucket?.name.orEmpty()
                    if (isChangeThreadOf(name)) {
                        // A change can leave the row as it is.
                        copyStored.get()?.let { unwrittenRows?.remove(name, it) }
                        copyStored.remove()
                    }
                    if (catchingUp[name]?.let { it.version ?: version } == version) catchingUp.remove(name)
                    // Outside the change threads this is the end of a download.
                    currentTask.get()?.finishedDownloadOf = CHANGE_THREAD_PREFIX + bucket?.name
                }
            }
        }

        override fun resetBucket(bucket: Bucket<*>?) {
            unwrittenRows?.removeAll(bucket?.name.orEmpty())
            ghosts.resetBucket(bucket)
        }

        // Simperium looks for the version and then reads it, and fails if a logout deletes it in between.
        override fun hasChangeVersion(bucket: Bucket<*>?): Boolean =
            unlessLoggingOut { ghosts.hasChangeVersion(bucket) } ?: false

        override fun getGhost(bucket: Bucket<*>?, key: String?): Ghost {
            if (key != null) {
                noteStartOfLogin(key)
                noteDropped(key)
                // A refused deletion takes no synced copy. What reads it next is a later change, such as another
                // device's deletion.
                if (answeredDeletion.get() == key) answeredDeletion.remove()
            }

            return ghosts.getGhost(bucket, key)
        }
    }.also { ghostStore = ghosts }

    private fun isNewHere(ghost: Ghost?) = ghost?.version == 0 && !isServerWrite()

    private fun guard(stores: StorageProvider) = object : StorageProvider {
        override fun <T : Syncable> createStore(name: String?, schema: BucketSchema<T>?): BucketStore<T> =
            stores.createStore(name, schema).let { store ->
                if (name != null) this@BackgroundWrites.stores[name] = store
                guard(store, name.orEmpty())
            }
    }

    private fun guard(provider: ChannelProvider) = object : ChannelProvider by provider {
        override fun buildChannel(bucket: Bucket<*>): Bucket.Channel {
            val channel = provider.buildChannel(bucket)
            channels[CHANGE_THREAD_PREFIX + bucket.name] = channel
            val changeLock = changeLockOf(channel)
            if (changeLock == null) {
                logUnguarded(bucket.name)
            } else {
                changeLocks[bucket.name] = changeLock
            }
            changeThreads[bucket.remoteName] = CHANGE_THREAD_PREFIX + bucket.name
            endTransactionsOfReindex(bucket)

            val guarded = revisionRequests.guard(channel)

            return object : Bucket.Channel by guarded {
                override fun start() {
                    answerRefusedNow()
                    guarded.start()
                }

                // Queueing a change writes to the store too, when it takes the place of an older one.
                override fun queueLocalChange(key: String?): Change? {
                    val note = currentTask.get()?.saving?.takeIf { it.simperiumKey == key }
                        ?: return guarded.queueLocalChange(key)

                    return reportingFailure(note) { guarded.queueLocalChange(key) }
                }

                // Simperium's own forgets the changes that were sent and not answered yet. Other threads may be going
                // through them, and would crash, and it leaves their timers running. This only deletes the stored ones,
                // which would be back once the process is gone. For the others see [giveUpOnEarlierChanges].
                override fun reset() {
                    changeQueue?.reset(bucket)
                }

                override fun queueLocalDeletion(note: Syncable): Change {
                    writeUnlessLoggedOut({ endLocalChange(note) }) {
                        if (bucket.name == Note.BUCKET_NAME) unsentTexts?.removeAll(note.simperiumKey)
                    }
                    return channel.queueLocalDeletion(note)
                }
            }
        }
    }

    // Without it, answers are stored as Simperium does.
    private fun changeLockOf(channel: Bucket.Channel): Any? = runCatching {
        val processor = fieldOf(channel, "mChangeProcessor")
        processor?.let { fieldOf(it, "mLock") }
    }.getOrNull()

    // Only a release build renames what the lock is found by, see proguard-rules.pro.
    private fun logUnguarded(bucketName: String) {
        val message = "No lock for changes to $bucketName, so answers are stored unguarded"
        AppLog.add(AppLog.Type.SYNC, message)
        Log.w("BackgroundWrites", message)
    }

    private fun fieldOf(owner: Any, name: String): Any? =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)

    // Simperium's reindexer writes to the store as it is. When it fails it reports the index all the same, on its
    // thread.
    @Suppress("UNCHECKED_CAST")
    private fun endTransactionsOfReindex(bucket: Bucket<*>) {
        (bucket as Bucket<Syncable>).addOnNetworkChangeListener { _, type, _ ->
            if (type == Bucket.ChangeType.INDEX) endTransactions()
        }
    }

    private fun <R> reportingFailure(note: Note, write: () -> R): R = try {
        endingOwnTransactions(write)
    } catch (exception: SQLiteException) {
        if (!exception.isFromLackOfRoom()) throw exception
        endTransactions()
        if (!note.onStoreFailed()) throw exception
        throw StoreFailedException()
    }

    /** Returns false if there was no room for [write]. */
    private fun wroteWithRoom(write: () -> Unit): Boolean = try {
        endingOwnTransactions(write)
        true
    } catch (exception: SQLiteException) {
        if (!exception.isFromLackOfRoom()) throw exception
        endTransactions()
        false
    }

    // A save of the write queue reports its failure; anything else goes on without the write.
    private fun keepingGoing(write: () -> Unit) {
        if (currentTask.get()?.saving != null) write() else wroteWithRoom(write)
    }

    /** Stores what the server sent, or nothing more of the bucket until it asks the server again. */
    private fun storedFromServer(bucketName: String?, write: () -> Unit): Boolean {
        val name = bucketName.orEmpty()
        if (name in behind) return false
        if (wroteWithRoom(write)) return true

        behind.add(name)
        closedUntil = SystemClock.elapsedRealtime() + CLOSED_FOR_ROOM_MILLIS
        connection?.close()
        // A download of the notes needs room for its records too, and starts over until there is. So the user is told.
        if (isStoringDownload()) onWriteDropped()
        return false
    }

    private fun isServerWrite(): Boolean =
        currentTask.get()?.isFromServer ?: Thread.currentThread().name.startsWith(CHANGE_THREAD_PREFIX)

    // Also when the failure isn't a lack of room: whoever catches it can go on, as Simperium does for what its
    // listeners throw. A transaction that was open before [write] is left to whoever began it.
    private fun <R> endingOwnTransactions(write: () -> R): R {
        val wasInTransaction = database?.inTransaction() == true

        return try {
            write()
        } catch (exception: SQLiteException) {
            if (!wasInTransaction) endTransactions()
            throw exception
        }
    }

    // Simperium's indexing begins a transaction and doesn't end it when a delete in it fails. Its thread would keep
    // the database's only connection for good.
    private fun endTransactions() {
        val database = database ?: return
        while (database.inTransaction()) {
            try {
                database.endTransaction()
            } catch (_: SQLiteException) {
                // SQLite had rolled it back by itself, and the transaction is over all the same.
            }
        }
    }

    // SQLite can roll a transaction back by itself when there is no room, and ending it then only reports that.
    private fun SQLiteException.isFromLackOfRoom() = this is SQLiteFullException || this is SQLiteDiskIOException ||
        message?.contains("no transaction is active") == true

    private fun writeUnlessLoggedOut(onLocalChangeDiscarded: () -> Unit = {}, write: () -> Unit) {
        val task = currentTask.get()

        // A logout waits for the writes that have started, so that it empties the bucket after them.
        val isWritten = unlessLoggingOut {
            val writeLogin = threadLogin() ?: login
            (writeLogin == login).also { isCurrent -> if (isCurrent) write() }
        } ?: false

        if (!isWritten && task != null && !task.isDownload) {
            onLocalChangeDiscarded()
        }
    }

    /**
     * Runs [action] when no logout is under way. The change threads and the socket's thread don't wait for one, and get
     * null. They can have Simperium's lock on a channel's changes, which other threads wait for, and the logout is the
     * end of whatever they write.
     */
    private fun <T> unlessLoggingOut(action: () -> T): T? {
        val readLock = lock.readLock()
        val canWait = currentTask.get()?.isInPool ?: (threadLogin() == null)

        if (canWait) {
            readLock.lock()
        } else if (!readLock.tryLock()) {
            return null
        }

        return try {
            action()
        } finally {
            readLock.unlock()
        }
    }

    // Throwing skips the rest of Bucket.sync's task: queueing the change to be sent, and reporting it to listeners.
    private fun endLocalChange(note: Syncable): Nothing {
        (note as? Note)?.onWriteDiscarded()
        throw DiscardedWriteException()
    }

    private fun endTask(change: Change): Nothing {
        localChanges.remove(change.changeId)
        throw DiscardedWriteException()
    }

    // A task that a logout overtook on its way to Simperium's queue must not replace a change of the next login there.
    private fun endIfLoggedOut() {
        val task = currentTask.get() ?: return

        if (task.isInPool && task.login != login) {
            throw DiscardedWriteException()
        }
    }

    private fun localChangesOf(bucketName: String): List<LocalChange> =
        synchronized(localChanges) { localChanges.values.filter { it.change.bucketName == bucketName } }

    /** Whether [change] was made in an earlier login. */
    private fun isOld(change: Change): Boolean = (localChanges[change.changeId]?.login ?: login) != login

    // One of an earlier login can still be in Simperium's list of sent changes, or be sent by its timer right now.
    private fun forget(change: Change) {
        if (localChanges[change.changeId]?.login == login) {
            localChanges.remove(change.changeId)
        }
    }

    /** The name of the change thread that this is, if what it does belongs to an earlier login. */
    private fun outdatedChangeThread(): String? = Thread.currentThread().name.takeIf {
        it.startsWith(CHANGE_THREAD_PREFIX) && threadLogin() != login
    }

    /**
     * The change thread looks up the ghost of [key], or deletes it, for something the server sent in an earlier login.
     * If that doesn't fit the ghost, or is a delete, Simperium then drops every change of the key that waits to be
     * sent, without a word. The current login's are queued again at the marker, see [queueDroppedChangesAgain].
     *
     * A listener that looks the entity up afterwards ends up here too. Queueing a change again that is still in the
     * queue does no harm: it takes the other one's place, or finds nothing left to send.
     */
    private fun noteDropped(key: String) {
        val bucketName = outdatedChangeThread()?.removePrefix(CHANGE_THREAD_PREFIX) ?: return
        val dropped = waitingChangesOf(bucketName).filter { it.change.key == key && !it.isDropped }
        dropped.forEach { it.isDropped = true }
        justDropped.set(dropped)
    }

    // It did fit. Simperium keeps the newest change of the key, and creates an entity with an empty ghost first.
    private fun noteApplied(ghost: Ghost) {
        if (outdatedChangeThread() == null) return

        if (ghost.version > 0) {
            justDropped.get()?.lastOrNull()?.isDropped = false
        }

        justDropped.remove()
    }

    // The ghost was looked up to send [change], and not for the server. It was still in Simperium's queue, and so is
    // everything that was queued after it.
    private fun noteTakenUp(change: Change) {
        if (outdatedChangeThread() == null) return

        val waiting = waitingChangesOf(change.bucketName).filter { it.change.key == change.key }
        val stillWaiting = if (isOld(change)) waiting else waiting.dropWhile { it.change !== change }
        stillWaiting.forEach { it.isDropped = false }
    }

    // Before it is stored as queued. A later one can take its place before it goes out, which says as much.
    //
    // What the change thread queues while it applies another device's change is that change merged with what is here,
    // so it needs no answer once the ghost has moved. What other threads queue can be the user taking an edit back,
    // even if the ghost has moved since.
    private fun markFollowed(queued: Change) {
        var earlier = localChangesOf(queued.bucketName).filter { it.change.key == queued.key }
        if (earlier.isEmpty()) return

        if (Thread.currentThread().name == CHANGE_THREAD_PREFIX + queued.bucketName) {
            val version = ghostVersion(queued)
            earlier = earlier.filter { it.message == null || it.sentAgainst == version }
        }
        earlier.forEach { it.isFollowed = true }
    }

    /** The changes of the current login that weren't sent yet, the oldest first. */
    private fun waitingChangesOf(bucketName: String): List<LocalChange> =
        localChangesOf(bucketName).filter { it.login == login && !it.isSent }

    // Takes Simperium's lock on the bucket's changes.
    private fun giveUpOnEarlierChanges(bucketName: String) {
        givenUpLogins[bucketName] = login
        localChangesOf(bucketName).filter { it.login != login }.forEach { giveUpOn(it.change) }
    }

    /**
     * Answers [change] in place of the server, as one that it already has. That makes Simperium forget this change and
     * nothing else, stop its timer, and go on with the next one of the same key. If the change is still waiting to be
     * sent, Simperium ignores the answer. It gets another once the change thread has tried to send it.
     */
    private fun giveUpOn(change: Change) {
        val answer = JSONObject()
            .put(RemoteChange.CLIENT_KEY, "")
            .put(RemoteChange.ID_KEY, change.key)
            .put(RemoteChange.CHANGE_IDS_KEY, JSONArray(listOf(change.changeId)))
            .put(RemoteChange.ERROR_KEY, RemoteChange.ResponseCode.DUPLICATE_CHANGE.code)

        receive(CHANGE_THREAD_PREFIX + change.bucketName, listOf(answer))
    }

    /** The login this thread works for, or null for a thread of the app. */
    private fun threadLogin(): Int? {
        currentTask.get()?.let { return it.login }
        val name = Thread.currentThread().name
        return if (name.startsWith(CHANGE_THREAD_PREFIX)) changeLogins[name] ?: FIRST_LOGIN else null
    }

    private fun runAs(task: Task, action: () -> Unit) {
        val outerTask = currentTask.get()
        currentTask.set(task)

        try {
            action()
        } finally {
            currentTask.set(outerTask)
        }
    }

    /**
     * A change that deletes a note no bucket has: no real key has a slash. The change thread looks for the note's ghost
     * before anything else, which [noteStartOfLogin] sees, and then gives up on the change.
     */
    private fun startOfLogin(login: Int) =
        JSONObject("""{"clientid":"","id":"$MARKER_KEY_PREFIX$login","ccids":[],"cv":"","o":"-"}""")

    /** The login that a marker with this [key] starts, or null if it isn't the key of one. */
    private fun markedLogin(key: String): Int? {
        if (!key.startsWith(MARKER_KEY_PREFIX)) return null
        return key.removePrefix(MARKER_KEY_PREFIX).toIntOrNull()?.takeIf { it in FIRST_LOGIN + 1..login }
    }

    // The change thread has Simperium's lock on the channel's changes here.
    private fun noteStartOfLogin(key: String) {
        val name = Thread.currentThread().name
        val nextLogin = markedLogin(key)

        if (nextLogin == null || !name.startsWith(CHANGE_THREAD_PREFIX) || nextLogin == threadLogin()) {
            return
        }

        val lastLogin = changeLogins.put(name, nextLogin) ?: FIRST_LOGIN
        val bucketName = name.removePrefix(CHANGE_THREAD_PREFIX)
        // The ones before those have been given up on twice by now.
        localChangesOf(bucketName).filter { it.login < lastLogin }.forEach { localChanges.remove(it.change.changeId) }

        if (nextLogin == login) {
            queueDroppedChangesAgain(bucketName)
        }
    }

    // Only the newest of a key counts. A modify sends all that is new in the entity, and nothing is left to send of one
    // that was deleted. If that one is gone from Simperium's queue then the older ones are too, so this replaces none.
    private fun queueDroppedChangesAgain(bucketName: String) {
        val channel = channels[CHANGE_THREAD_PREFIX + bucketName] ?: return

        for ((key, waiting) in waitingChangesOf(bucketName).groupBy { it.change.key }) {
            // Simperium may have one of them in its list of sent changes, if there was no connection. So they are still
            // known as this login's.
            waiting.filter { it.isDropped }.forEach { changeQueue?.onDequeueChange(it.change) }
            val newest = waiting.last()

            if (newest.isDropped && newest.change.isModifyOperation) {
                channel.queueLocalChange(key)
            } else if (newest.isDropped) {
                channel.queueLocalDeletion(DeletedEntity(key))
            }
        }
    }

    /** All that Simperium needs of an entity to queue its delete. */
    private class DeletedEntity(private val key: String) : Syncable() {
        override fun getSimperiumKey(): String = key
        override fun getDiffableValue(): JSONObject = JSONObject()
    }

    /** Whether a channel's [command] may go to the server, which has the account that is logged in now. */
    private fun canSend(command: String): Boolean {
        val content = command.substringAfter(':')

        return when {
            login == FIRST_LOGIN -> true
            command.startsWith(CHANGE_COMMAND) ->
                (localChanges[JSONObject(content).optString(Change.CHANGE_ID_KEY)]?.login ?: login) == login
            // Giving up on a change from the server, Simperium asks for the note. It does so for a marker too.
            command.startsWith(ENTITY_COMMAND) ->
                markedLogin(content.substringBeforeLast('.')) == null && (threadLogin() ?: login) == login
            else -> true
        }
    }

    /**
     * Knows which login each channel of a socket was started in. A message starts with the number of its channel,
     * except for heartbeats and the log level. All sockets call their listeners on one thread, so nothing of an old one
     * ends up behind the marker, which goes ahead of a channel's first message in a login, or if that has a
     * [Download], ahead of what waited for its end.
     *
     * There is no marker in the login that a channel was first started in, one of [firstLogins]. Its queue is empty
     * then and its change thread hasn't run, so that is just told the login. [answeredLogins] has the last login that
     * the server sent something to each channel in.
     */
    private inner class SocketListener(
        private val listener: ConnectionListener,
        private val firstLogins: MutableMap<String, Int>,
        private val answeredLogins: MutableMap<String, Int>,
    ) : ConnectionListener by listener {
        private val logins = ConcurrentHashMap<String, Int>()
        private val threads = ConcurrentHashMap<String, String>()

        // The channels that got what they had missed, or the start of a download, over this connection. Only the
        // socket's thread uses it.
        private val answered = HashSet<String>()

        // When each channel last got a part of a download.
        private val downloadMessages = ConcurrentHashMap<String, Long>()

        @Volatile
        private var isClosed = false
        private val revisions = revisionRequests.Connection()

        // What was asked for before this connection, and not answered.
        private var unanswered = emptyList<Rejected>()
        private val toldWhatWasMissed = HashSet<String>()

        override fun onConnect(connection: Connection) = unlessDisconnected {
            val guarded = guard(connection)
            this@BackgroundWrites.connection = guarded
            unanswered = synchronized(rejected) { rejected.toList() }
            // A save can have failed while this socket was on its way.
            if (isClosedForRoom) guarded.close() else listener.onConnect(guarded)
        }

        private fun guard(connection: Connection) =
            object : Connection by connection {
                override fun close() {
                    isClosed = true
                    connection.close()
                }

                override fun send(message: String) {
                    val channel = message.substringBefore(':')
                    val command = message.substringAfter(':')

                    if (command.startsWith(START_COMMAND)) {
                        noteStart(channel, JSONObject(command.removePrefix(START_COMMAND)))
                    }

                    // Without a login the channel never starts, but Simperium still sends unanswered changes again.
                    if (command.startsWith(CHANGE_COMMAND) && !logins.containsKey(channel)) return

                    if (canSend(command) && !isDownloading(channel, command) && !isCatchingUp(channel, command)) {
                        // Before it is sent, as the answer can be there at once.
                        if (command.startsWith(ENTITY_COMMAND)) revisions.send(message)
                        if (command.startsWith(CHANGE_COMMAND)) noteSent(channel, command)
                        if (command.startsWith(ENTITY_COMMAND)) noteRejected(channel, message)
                        connection.send(message)

                        if (command.startsWith(START_COMMAND)) {
                            senders[threads.getValue(channel)] = { send("$channel:$it") }
                        }
                    }
                }
            }

        private fun noteSent(channel: String, command: String) {
            val content = JSONObject(command.removePrefix(CHANGE_COMMAND))
            val localChange = localChanges[content.optString(Change.CHANGE_ID_KEY)] ?: return

            // A delete names no version.
            localChange.sentAgainst = if (localChange.change.operation == Change.OPERATION_REMOVE) {
                ghostVersion(localChange.change)
            } else {
                content.optInt(Change.SOURCE_VERSION_KEY)
            }
            localChange.message = command
        }

        // Only a change that can't be applied makes the change thread ask for a version.
        private fun noteRejected(channel: String, request: String) {
            val thread = threads[channel]?.takeIf { it == Thread.currentThread().name } ?: return
            val key = request.substringAfter(':').removePrefix(ENTITY_COMMAND).substringBeforeLast('.')
            val bucketName = thread.removePrefix(CHANGE_THREAD_PREFIX)
            val waiting = waitingChangesOf(bucketName).filter { it.change.key == key }
            val asked =
                Rejected(request, bucketName, key, waiting, ghostVersion(bucketName, key), hasRow(bucketName, key))
            synchronized(rejected) { rejected.add(asked) }
        }

        /**
         * The answer to a change that couldn't be applied, with the changes of the note that Simperium dropped then.
         * Null for other answers, and for one that an open load needs, as the one for the change follows. An answer
         * without the data brings nothing, so what was dropped goes back at once.
         */
        private fun answerForChange(thread: String, answer: String): EntityAnswer? {
            val request = answer.substringBefore('\n')
            if (revisions.isForALoad(request)) return null

            val asked = synchronized(rejected) {
                rejected.firstOrNull { it.request == request }?.also { rejected.remove(it) }
            } ?: return null
            val version = request.substringAfterLast('.').toIntOrNull() ?: return null
            val lock = changeLocks[asked.bucketName] ?: return null
            val entityAnswer = EntityAnswer(asked, version, answer, lock)

            // Not in the middle of what the change thread applies, which can make the note again.
            if (entityAnswer.ghost == null) synchronized(lock) { queueAgain(asked, isMadeAgain(asked)) }

            return entityAnswer.takeIf { it.ghost != null }
        }

        // What the answers to an earlier connection's requests would have put back, once this one has told the channel
        // what it missed.
        private fun queueUnanswered(bucketName: String) {
            val answerless = synchronized(rejected) {
                unanswered.filter { it.bucketName == bucketName && rejected.remove(it) }
            }
            val lock = changeLocks[bucketName] ?: return
            synchronized(lock) { answerless.forEach { queueAgain(it, isMadeAgain(it)) } }
        }

        // Also when the socket was given up on for going unanswered, so what is still on its way from it may be
        // skipped, as below.
        override fun onDisconnect(exception: Exception?) {
            isClosed = true
            listener.onDisconnect(exception)
        }

        // Simperium restarts its heartbeat timer before it looks at a message, and after connecting. A disconnect on
        // the main thread can cancel the new timer before it is scheduled, and nothing catches that. The disconnect
        // closes the connection first, so what is skipped here belonged to a connection that is gone. Release builds
        // rename and merge Simperium's classes, so only the frame of Java's Timer can be told by name.
        private fun unlessDisconnected(deliver: () -> Unit) {
            try {
                deliver()
            } catch (exception: IllegalStateException) {
                val isFromTimer = exception.stackTrace.firstOrNull()?.className == Timer::class.java.name

                if (!isClosed || !isFromTimer) throw exception
            }
        }

        // As in a first login, nothing is sent before the end of the download. Simperium sends it five seconds later.
        private fun isDownloading(channel: String, command: String): Boolean {
            if (!command.startsWith(CHANGE_COMMAND)) return false
            val thread = threads[channel] ?: return false
            if (downloads[thread]?.isOver == false) return true

            // A download in the same login. Simperium can fail to finish one, so it can't hold changes for good.
            val last = downloadMessages[channel] ?: return false
            return (channels[thread] as? Channel)?.haveCompleteIndex() == false &&
                SystemClock.elapsedRealtime() - last < DOWNLOAD_SILENCE_MILLIS
        }

        // Simperium sends it five seconds later.
        private fun isCatchingUp(channel: String, command: String): Boolean {
            if (!command.startsWith(CHANGE_COMMAND)) return false
            val catchUp = threads[channel]?.let { catchingUp[it.removePrefix(CHANGE_THREAD_PREFIX)] } ?: return false
            return SystemClock.elapsedRealtime() < catchUp.until
        }

        private fun noteMissed(thread: String, command: String) {
            val name = thread.removePrefix(CHANGE_THREAD_PREFIX)
            val catchUp = catchingUp[name]?.takeIf { it.version == null } ?: return
            val missed = try {
                JSONArray(command.removePrefix(CHANGE_COMMAND))
            } catch (_: JSONException) {
                return
            }

            if (missed.length() == 0) {
                catchingUp.remove(name)
            } else {
                val last = missed.optJSONObject(missed.length() - 1)
                catchUp.version = last?.optString(RemoteChange.CHANGE_VERSION_KEY)?.takeIf { it.isNotEmpty() }
            }
        }

        private fun noteStart(channel: String, start: JSONObject) {
            val thread = changeThreads.getValue(start.getString(Channel.FIELD_BUCKET_NAME))
            val bucketName = thread.removePrefix(CHANGE_THREAD_PREFIX)
            if (behind.remove(bucketName) || catchingUp.containsKey(bucketName)) catchingUp[bucketName] = CatchUp()
            val startLogin = login

            if (channel !in firstLogins) {
                firstLogins[channel] = startLogin
                changeLogins[thread] = startLogin
                markedLogins[thread] = startLogin
            }

            val isLaterDownload = firstLogins[channel] != startLogin &&
                start.getString(Channel.FIELD_COMMAND).startsWith(INDEX_COMMAND)

            if (isLaterDownload) {
                downloads[thread] = Download(startLogin, downloads[thread])
            } else {
                downloads.remove(thread)
            }

            threads[channel] = thread
            logins[channel] = startLogin
        }

        override fun onMessage(message: String) {
            // The server sends it again after the next connect.
            if (isClosedForRoom) return

            val channel = message.substringBefore(':')
            val channelLogin = logins[channel]

            if (channelLogin == null) {
                pass(message)
                if (channel == HEARTBEAT_CHANNEL) wakeChangeThreads()
            } else if (channelLogin == login) {
                val task = Task(channelLogin, isInPool = false, isFromServer = true)
                runAs(task) { deliver(channel, message, channelLogin) }
                endDownload(task)
            }
        }

        private fun deliver(channel: String, message: String, channelLogin: Int) {
            val thread = threads.getValue(channel)

            if (answeredLogins.put(channel, channelLogin) != channelLogin) {
                giveUpOnEarlierChanges(thread.removePrefix(CHANGE_THREAD_PREFIX))
            }

            val download = downloads[thread]
            val command = message.substringAfter(':')
            val isDownload = command == UNKNOWN_VERSION_COMMAND || command.startsWith(INDEX_COMMAND) ||
                command.startsWith(ENTITY_COMMAND)
            if (isDownload) downloadMessages[channel] = SystemClock.elapsedRealtime()

            if (command.startsWith(CHANGE_COMMAND)) {
                noteMissed(thread, command)
                noteAnswers(thread.removePrefix(CHANGE_THREAD_PREFIX), command)
            }

            if (command.startsWith(CHANGE_COMMAND) || command.startsWith(INDEX_COMMAND)) answered.add(channel)

            if (download == null) {
                unsentMarker(thread, channelLogin)?.let { receive(thread, listOf(it)) }
            } else if (command.startsWith(CHANGE_COMMAND) && download.hold(command.removePrefix(CHANGE_COMMAND))) {
                return
            }

            if (command.startsWith(ENTITY_COMMAND)) handedOver.set(answerForChange(thread, message))
            try {
                pass(message)
            } finally {
                handedOver.remove()
            }

            if (channel in answered && toldWhatWasMissed.add(channel)) {
                queueUnanswered(thread.removePrefix(CHANGE_THREAD_PREFIX))
                // So that a task ends, after which what an earlier process recorded is looked at.
                (channels[thread] as? Channel)?.bucket?.executeAsync {}
            }
        }

        // Simperium's thread looks for changes and only then goes to wait, so it misses what arrives in between. A
        // heartbeat is answered once nothing has come for ten seconds, when nothing else would wake it. A channel that
        // has not been told what it missed must not send its changes yet.
        private fun wakeChangeThreads() {
            if (isClosed) return

            threads.forEach { (channel, thread) ->
                val hasIndex = (channels[thread] as? Channel)?.haveCompleteIndex() == true

                // There is no complete index during a download.
                if (hasIndex && channel in answered && logins[channel] == login) {
                    receive(thread, emptyList())
                }
            }
        }

        private fun pass(message: String) {
            val deliver = { unlessDisconnected { listener.onMessage(message) } }

            if (message.substringAfter(':').startsWith(ENTITY_COMMAND)) {
                revisions.receive(message, deliver)
            } else {
                deliver()
            }
        }
    }

    companion object {
        private const val FIRST_LOGIN = 0
        private const val WAKE_AGAIN_MILLIS = 200L
        private const val CLOSED_FOR_ROOM_MILLIS = 30_000L
        private const val REFUSED_MILLIS = 15_000L
        private const val CATCH_UP_MILLIS = 60_000L
        private const val CHANGE_THREAD_PREFIX = "simperium.processor."
        private const val MARKER_KEY_PREFIX = "login/"
        private const val START_COMMAND = "init:"
        private const val CHANGE_COMMAND = "c:"
        private const val INDEX_COMMAND = "i:"
        private const val UNKNOWN_VERSION_COMMAND = "cv:?"
        private const val DOWNLOAD_SILENCE_MILLIS = 60_000L
        private const val RESEND_MILLIS = 5_000L

        // A minute, connected.
        private const val WAITS_FOR_ANSWER = 12
        private const val ENTITY_COMMAND = "e:"
        private const val HEARTBEAT_CHANNEL = "h"
    }
}
