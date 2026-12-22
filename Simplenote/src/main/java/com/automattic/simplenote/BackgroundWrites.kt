package com.automattic.simplenote

import com.automattic.simplenote.models.Note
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
import com.simperium.client.GhostStorageProvider
import com.simperium.client.RemoteChange
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider
import com.simperium.storage.StorageProvider.BucketStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.inject.Inject
import javax.inject.Singleton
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
 *   the next login's changes start, see [startOfLogin].
 *
 * The changes made here belong to a login too. Simperium keeps them, and the timers that send them again, until the
 * server answers. Once their login is over they are not sent, and are answered here instead: see [giveUpOn].
 *
 * The app's own threads only create notes, which they can do without a login. Those are written as before.
 */
@Singleton
class BackgroundWrites @Inject constructor() {
    private class DiscardedWriteException : RuntimeException("Discarded a write from before the logout")

    /** What a thread of the pool or the socket's thread is doing, and the login it does that for. */
    private class Task(val login: Int, val isInPool: Boolean) {
        var isDownload = false
    }

    /** A change made here that the server hasn't answered, and the login it was made in. */
    private class LocalChange(val change: Change, val login: Int) {
        @Volatile
        var isSent = false
    }

    // Held by a logout, and shared by the writes. Nothing waits for another thread while it has this.
    private val lock = ReentrantReadWriteLock()

    @Volatile
    private var login = FIRST_LOGIN

    // The task that runs on this thread.
    private val currentTask = ThreadLocal<Task>()

    // The login whose changes each bucket's change thread is at, and its channel, by the name of the thread.
    private val changeLogins = ConcurrentHashMap<String, Int>()
    private val channels = ConcurrentHashMap<String, Bucket.Channel>()

    // By the id of the change, the oldest first.
    private val localChanges = Collections.synchronizedMap(LinkedHashMap<String, LocalChange>())

    // The login in which each bucket's earlier changes were last given up on, and where Simperium keeps its changes.
    private val givenUpLogins = ConcurrentHashMap<String, Int>()

    @Volatile
    private var changeQueue: Channel.Serializer? = null

    /** Runs [reset], which empties the buckets, and discards every write of the login that ends with it. */
    fun discardDuring(reset: () -> Unit) = lock.write {
        try {
            reset()
        } finally {
            login++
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
        // The last login that each channel got a marker for. It stays in the channel's queue when a socket is gone.
        val markedLogins = ConcurrentHashMap<String, Int>()
        return ConnectionProvider { listener -> sockets.connect(SocketListener(listener, markedLogins)) }
    }

    /** [queue], which stores the changes made here, and is told about each. Simperium has its lock on them then. */
    fun guardQueue(queue: Channel.Serializer): Channel.Serializer = object : Channel.Serializer by queue {
        // After the process was gone. A logout has deleted what was left of its login.
        override fun restore(bucket: Bucket<*>?): Channel.SerializedQueue = queue.restore(bucket).also { restored ->
            (restored.pending.values + restored.queued).forEach { localChanges[it.changeId] = LocalChange(it, login) }
        }

        override fun onQueueChange(change: Change) {
            val localChange = LocalChange(change, threadLogin() ?: login)
            endIfLoggedOut()

            // The next login's first change doesn't have to wait for the answer to an old one of the same key.
            if (localChange.login == login && (givenUpLogins[change.bucketName] ?: FIRST_LOGIN) != login) {
                giveUpOnEarlierChanges(change.bucketName)
            }

            localChanges[change.changeId] = localChange
            writeUnlessLoggedOut({ endTask(change) }) { queue.onQueueChange(change) }
        }

        // Also when a newer change takes its place.
        override fun onDequeueChange(change: Change) {
            endIfLoggedOut()
            forget(change)
            queue.onDequeueChange(change)
        }

        override fun onSendChange(change: Change) {
            val localChange = localChanges[change.changeId]

            if (localChange != null && localChange.login != login) {
                // The socket has kept it back.
                giveUpOn(change)
            } else {
                localChange?.isSent = true
                queue.onSendChange(change)
            }
        }

        override fun onAcknowledgeChange(change: Change) {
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
            } catch (_: DiscardedWriteException) {
                // Simperium's task has released its lock on the note.
            }
        }
    }

    internal fun <T : Syncable> guard(store: BucketStore<T>): BucketStore<T> = object : BucketStore<T> by store {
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
            writeUnlessLoggedOut { ghosts.saveGhost(bucket, ghost) }
        }

        override fun deleteGhost(bucket: Bucket<*>?, key: String?) =
            writeUnlessLoggedOut { ghosts.deleteGhost(bucket, key) }

        // The last of them stores the version it downloaded. The next login would then download only later changes.
        override fun setChangeVersion(bucket: Bucket<*>?, version: String?) {
            currentTask.get()?.isDownload = true
            writeUnlessLoggedOut { ghosts.setChangeVersion(bucket, version) }
        }

        // Simperium looks for the version and then reads it, and fails if a logout deletes it in between.
        override fun hasChangeVersion(bucket: Bucket<*>?): Boolean =
            unlessLoggingOut { ghosts.hasChangeVersion(bucket) } ?: false

        override fun getGhost(bucket: Bucket<*>?, key: String?): Ghost {
            if (key != null) noteStartOfLogin(key)
            return ghosts.getGhost(bucket, key)
        }
    }

    private fun guard(stores: StorageProvider) = object : StorageProvider {
        override fun <T : Syncable> createStore(name: String?, schema: BucketSchema<T>?): BucketStore<T> =
            guard(stores.createStore(name, schema))
    }

    private fun guard(provider: ChannelProvider) = object : ChannelProvider by provider {
        override fun buildChannel(bucket: Bucket<*>): Bucket.Channel {
            val channel = provider.buildChannel(bucket)
            channels[CHANGE_THREAD_PREFIX + bucket.name] = channel

            return object : Bucket.Channel by channel {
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

    // One of an earlier login can still be in Simperium's list of sent changes, or be sent by its timer right now.
    private fun forget(change: Change) {
        if (localChanges[change.changeId]?.login == login) {
            localChanges.remove(change.changeId)
        }
    }

    // Call with Simperium's lock on the bucket's changes.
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

        (channels[CHANGE_THREAD_PREFIX + change.bucketName] as? Channel)?.receiveMessage("c:[$answer]")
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
        """[{"clientid":"","id":"$MARKER_KEY_PREFIX$login","ccids":[],"cv":"","o":"-"}]"""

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
        giveUpOnEarlierChanges(bucketName)
        // The ones before those have been given up on twice by now.
        localChangesOf(bucketName).filter { it.login < lastLogin }.forEach { localChanges.remove(it.change.changeId) }

        // If one of the last login's changes had the same key, as the preferences always do, Simperium has dropped what
        // was waiting to be sent for it. Queueing a change again replaces the one that is there.
        for (waiting in localChangesOf(bucketName)) {
            if (waiting.login == nextLogin && !waiting.isSent && waiting.change.isModifyOperation) {
                changeQueue?.onDequeueChange(waiting.change)
                localChanges.remove(waiting.change.changeId)
                channels[name]?.queueLocalChange(waiting.change.key)
            }
        }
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
     * ends up behind the marker, which goes ahead of a channel's first message after a logout and a login. Without a
     * logout there is none, because it would wake the change thread before the server has sent what was missed.
     */
    private inner class SocketListener(
        private val listener: ConnectionListener,
        private val markedLogins: MutableMap<String, Int>,
    ) : ConnectionListener by listener {
        private val logins = ConcurrentHashMap<String, Int>()

        override fun onConnect(connection: Connection) = listener.onConnect(
            object : Connection by connection {
                override fun send(message: String) {
                    val command = message.substringAfter(':')

                    if (command.startsWith(START_COMMAND)) {
                        logins[message.substringBefore(':')] = login
                    }

                    if (canSend(command)) {
                        connection.send(message)
                    }
                }
            }
        )

        override fun onMessage(message: String) {
            val channel = message.substringBefore(':')
            val channelLogin = logins[channel]

            if (channelLogin == null) {
                listener.onMessage(message)
            } else if (channelLogin == login) {
                runAs(Task(channelLogin, isInPool = false)) {
                    if ((markedLogins.put(channel, channelLogin) ?: FIRST_LOGIN) != channelLogin) {
                        listener.onMessage("$channel:c:${startOfLogin(channelLogin)}")
                    }

                    listener.onMessage(message)
                }
            }
        }
    }

    companion object {
        private const val FIRST_LOGIN = 0
        private const val CHANGE_THREAD_PREFIX = "simperium.processor."
        private const val MARKER_KEY_PREFIX = "login/"
        private const val START_COMMAND = "init:"
        private const val CHANGE_COMMAND = "c:"
        private const val ENTITY_COMMAND = "e:"
    }
}
