package com.automattic.simplenote

import android.database.sqlite.SQLiteBlobTooBigException
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.models.ChangeThreadWrites
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.isCausedByTooLongRow
import com.simperium.android.WebSocketManager.Connection
import com.simperium.android.WebSocketManager.ConnectionListener
import com.simperium.android.WebSocketManager.ConnectionProvider
import com.simperium.client.Bucket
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.schedule
import kotlin.concurrent.write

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
 */
@Singleton
class BackgroundWrites @Inject constructor() : ChangeThreadWrites {
    private class DiscardedWriteException : RuntimeException("Discarded a write from before the logout")

    /** What a thread of the pool or the socket's thread is doing, and the login it does that for. */
    private class Task(val login: Int, val isInPool: Boolean) {
        var isDownload = false

        // The change thread of the bucket whose download this has ended.
        var finishedDownloadOf: String? = null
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

    // The guarded store of each bucket, by the bucket's name.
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

    // Only the number: a synced copy can be too long to read.
    private fun ghostVersion(change: Change): Int {
        val channel = channels[CHANGE_THREAD_PREFIX + change.bucketName] as? Channel

        return try {
            ghostStore?.getGhostVersion(channel?.bucket, change.key) ?: 0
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
            // None is sent again now, and they hold the text of the account that is gone.
            synchronized(localChanges) { localChanges.values.forEach { it.message = null } }
        }
    }

    override fun store(bucket: Bucket<Note>, note: Note) {
        @Suppress("UNCHECKED_CAST")
        val store = stores[bucket.name] as BucketStore<Note>?
        store?.save(note, note.simperiumKey, note.diffableValue.toString(), bucket.schema.indexesFor(note))
    }

    override fun sendAgainIfUnanswered(bucket: Bucket<Note>, key: String) {
        // For an earlier login's change thread this would take the place of a change of the current one.
        if (outdatedChangeThread() != null) return

        if (localChangesOf(bucket.name).any { it.change.key == key && it.login == login && it.isSent }) {
            channels[CHANGE_THREAD_PREFIX + bucket.name]?.queueLocalChange(key)
        }
    }

    /** [client] with a pool, stores and channels that take part in this. Its sockets and queue have to be too. */
    fun guard(client: ClientFactory): ClientFactory = object : ClientFactory by client {
        override fun buildExecutor(): Executor = guard(client.buildExecutor())

        override fun buildStorageProvider(): StorageProvider = guard(client.buildStorageProvider())

        override fun buildGhostStorageProvider(): GhostStorageProvider = guard(client.buildGhostStorageProvider())

        override fun buildChannelProvider(appId: String?): ChannelProvider = guard(client.buildChannelProvider(appId))
    }

    /** [sockets] whose messages take part in this. */
    fun guardSockets(sockets: ConnectionProvider): ConnectionProvider {
        // They outlast a socket, and so does a marker in the queue of a channel.
        val firstLogins = ConcurrentHashMap<String, Int>()
        val answeredLogins = ConcurrentHashMap<String, Int>()
        return ConnectionProvider { listener -> sockets.connect(SocketListener(listener, firstLogins, answeredLogins)) }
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
            writeUnlessLoggedOut({ endTask(change) }) { queue.onQueueChange(change) }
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
            queue.onDequeueChange(change)
            if (isNothingToSend) giveUpOn(change)
        }

        override fun onSendChange(change: Change) {
            noteTakenUp(change)

            if (isOld(change)) {
                // The socket has kept it back.
                giveUpOn(change)
            } else {
                localChanges[change.changeId]?.isSent = true
                queue.onSendChange(change)
            }
        }

        override fun onAcknowledgeChange(change: Change) {
            if (isOld(change)) {
                // If the server refused it, Simperium would queue it again in place of a new one of the same key. It
                // does so only once.
                change.incrementRetryCount()
            }

            forget(change)
            queue.onAcknowledgeChange(change)
        }
    }.also { changeQueue = queue }

    internal fun guard(executor: Executor) = Executor { runnable ->
        // What a task hands over belongs to the task's login.
        val task = Task(threadLogin() ?: login, isInPool = true)

        executor.execute {
            try {
                runAs(task) { runnable.run() }
                endDownload(task)
            } catch (_: DiscardedWriteException) {
                // Simperium's task has released its lock on the note.
            }
        }
    }

    internal fun <T : Syncable> guard(store: BucketStore<T>): BucketStore<T> = object : BucketStore<T> by store {
        // Thrown as newer Android does, Bucket.get calls a note too long to read missing, which its callers and the
        // indexer cope with.
        override fun get(key: String?): T = try {
            store.get(key)
        } catch (exception: RuntimeException) {
            if (exception is SQLiteBlobTooBigException || !exception.isCausedByTooLongRow()) throw exception
            throw SQLiteBlobTooBigException(exception.message).apply { initCause(exception) }
        }

        override fun save(note: T, key: String?, json: String?, indexes: List<BucketSchema.Index>?) =
            writeUnlessLoggedOut({ endLocalChange(note) }) { store.save(note, key, json, indexes) }

        override fun delete(note: T) =
            writeUnlessLoggedOut({ endLocalChange(note) }) { store.delete(note) }
    }

    internal fun guard(ghosts: GhostStorageProvider): GhostStorageProvider = object : GhostStorageProvider by ghosts {
        // A task that stores a ghost first has downloaded the note. The channel counts these tasks, and after the next
        // login waits for every one before it syncs, so it must end normally, also when the logout comes halfway.
        override fun saveGhost(bucket: Bucket<*>?, ghost: Ghost?) {
            currentTask.get()?.isDownload = true
            if (ghost != null) noteApplied(ghost)
            writeUnlessLoggedOut { ghosts.saveGhost(bucket, ghost) }
        }

        override fun deleteGhost(bucket: Bucket<*>?, key: String?) {
            if (key != null) noteDropped(key)
            writeUnlessLoggedOut { ghosts.deleteGhost(bucket, key) }
        }

        // The last of them stores the version it downloaded. The next login would then download only later changes.
        override fun setChangeVersion(bucket: Bucket<*>?, version: String?) {
            currentTask.get()?.isDownload = true
            writeUnlessLoggedOut {
                ghosts.setChangeVersion(bucket, version)
                // Outside the change threads this is the end of a download.
                currentTask.get()?.finishedDownloadOf = CHANGE_THREAD_PREFIX + bucket?.name
            }
        }

        // Simperium looks for the version and then reads it, and fails if a logout deletes it in between.
        override fun hasChangeVersion(bucket: Bucket<*>?): Boolean =
            unlessLoggingOut { ghosts.hasChangeVersion(bucket) } ?: false

        override fun getGhost(bucket: Bucket<*>?, key: String?): Ghost {
            if (key != null) {
                noteStartOfLogin(key)
                noteDropped(key)
            }

            return ghosts.getGhost(bucket, key)
        }
    }.also { ghostStore = ghosts }

    private fun guard(stores: StorageProvider) = object : StorageProvider {
        override fun <T : Syncable> createStore(name: String?, schema: BucketSchema<T>?): BucketStore<T> =
            guard(stores.createStore(name, schema)).also { if (name != null) this@BackgroundWrites.stores[name] = it }
    }

    private fun guard(provider: ChannelProvider) = object : ChannelProvider by provider {
        override fun buildChannel(bucket: Bucket<*>): Bucket.Channel {
            val channel = provider.buildChannel(bucket)
            channels[CHANGE_THREAD_PREFIX + bucket.name] = channel
            changeThreads[bucket.remoteName] = CHANGE_THREAD_PREFIX + bucket.name

            val guarded = revisionRequests.guard(channel)

            return object : Bucket.Channel by guarded {
                // Simperium's own forgets the changes that were sent and not answered yet. Other threads may be going
                // through them, and would crash, and it leaves their timers running. This only deletes the stored ones,
                // which would be back once the process is gone. For the others see [giveUpOnEarlierChanges].
                override fun reset() {
                    changeQueue?.reset(bucket)
                }

                override fun queueLocalDeletion(note: Syncable): Change {
                    writeUnlessLoggedOut({ endLocalChange(note) }) {}
                    return channel.queueLocalDeletion(note)
                }
            }
        }
    }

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

        @Volatile
        private var isClosed = false
        private val revisions = revisionRequests.Connection()

        override fun onConnect(connection: Connection) = unlessDisconnected {
            listener.onConnect(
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

                        if (canSend(command) && !isDownloading(channel, command)) {
                            // Before it is sent, as the answer can be there at once.
                            if (command.startsWith(ENTITY_COMMAND)) revisions.send(message)
                            if (command.startsWith(CHANGE_COMMAND)) noteSent(channel, command)
                            connection.send(message)

                            if (command.startsWith(START_COMMAND)) {
                                senders[threads.getValue(channel)] = { send("$channel:$it") }
                            }
                        }
                    }
                }
            )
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
        private fun isDownloading(channel: String, command: String): Boolean =
            command.startsWith(CHANGE_COMMAND) && threads[channel]?.let { downloads[it] }?.isOver == false

        private fun noteStart(channel: String, start: JSONObject) {
            val thread = changeThreads.getValue(start.getString(Channel.FIELD_BUCKET_NAME))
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
            val channel = message.substringBefore(':')
            val channelLogin = logins[channel]

            if (channelLogin == null) {
                pass(message)
            } else if (channelLogin == login) {
                val task = Task(channelLogin, isInPool = false)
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

            if (download == null) {
                unsentMarker(thread, channelLogin)?.let { receive(thread, listOf(it)) }
            } else if (command.startsWith(CHANGE_COMMAND) && download.hold(command.removePrefix(CHANGE_COMMAND))) {
                return
            }

            pass(message)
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
        private const val CHANGE_THREAD_PREFIX = "simperium.processor."
        private const val MARKER_KEY_PREFIX = "login/"
        private const val START_COMMAND = "init:"
        private const val CHANGE_COMMAND = "c:"
        private const val INDEX_COMMAND = "i:"
        private const val RESEND_MILLIS = 5_000L

        // A minute, connected.
        private const val WAITS_FOR_ANSWER = 12
        private const val ENTITY_COMMAND = "e:"
    }
}
