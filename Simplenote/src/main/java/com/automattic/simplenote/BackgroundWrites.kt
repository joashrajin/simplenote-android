package com.automattic.simplenote

import com.automattic.simplenote.models.Note
import com.simperium.android.WebSocketManager.Connection
import com.simperium.android.WebSocketManager.ConnectionListener
import com.simperium.android.WebSocketManager.ConnectionProvider
import com.simperium.client.Bucket
import com.simperium.client.BucketSchema
import com.simperium.client.ChannelProvider
import com.simperium.client.ClientFactory
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider
import com.simperium.storage.StorageProvider.BucketStore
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
 * The app's own threads only create notes, which they can do without a login. Those are written as before.
 */
@Singleton
class BackgroundWrites @Inject constructor() {
    private class DiscardedWriteException : RuntimeException("Discarded a write from before the logout")

    /** What a thread of the pool or the socket's thread is doing, and the login it does that for. */
    private class Task(val login: Int, val isInPool: Boolean) {
        var isDownload = false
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

    /** Runs [reset], which empties the buckets, and discards every write of the login that ends with it. */
    fun discardDuring(reset: () -> Unit) = lock.write {
        try {
            reset()
        } finally {
            login++
        }
    }

    /** [client] with a pool, stores and channels that take part in this. Its sockets have to be guarded too. */
    fun guard(client: ClientFactory): ClientFactory = object : ClientFactory by client {
        override fun buildExecutor(): Executor = guard(client.buildExecutor())

        override fun buildStorageProvider(): StorageProvider = guard(client.buildStorageProvider())

        override fun buildGhostStorageProvider(): GhostStorageProvider = guard(client.buildGhostStorageProvider())

        override fun buildChannelProvider(appId: String?): ChannelProvider = guard(client.buildChannelProvider(appId))
    }

    /** [sockets] whose messages take part in this. */
    fun guardSockets(sockets: ConnectionProvider) =
        ConnectionProvider { listener -> sockets.connect(SocketListener(listener)) }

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
            noteStartOfLogin(key)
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
                // Forgets the changes that were sent and not answered yet. Other threads may be going through them, and
                // would crash, so this waits until the change thread gets to the next login: see [noteStartOfLogin].
                override fun reset() = Unit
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

    // The change thread has Simperium's lock on the channel's changes here.
    private fun noteStartOfLogin(key: String?) {
        val name = Thread.currentThread().name

        if (key == null || !key.startsWith(MARKER_KEY_PREFIX) || !name.startsWith(CHANGE_THREAD_PREFIX)) {
            return
        }

        val nextLogin = key.removePrefix(MARKER_KEY_PREFIX).toInt()
        val lastLogin = changeLogins.put(name, nextLogin) ?: FIRST_LOGIN

        // A socket that connects again within a login has a marker too.
        if (nextLogin != lastLogin) {
            channels[name]?.reset()
        }
    }

    /**
     * Knows which login each channel of a socket was started in. A message starts with the number of its channel,
     * except for heartbeats and the log level. All sockets call their listeners on one thread, so nothing of an old one
     * ends up behind the marker, which goes ahead of a channel's first message after a login.
     */
    private inner class SocketListener(private val listener: ConnectionListener) : ConnectionListener by listener {
        private val logins = ConcurrentHashMap<String, Int>()
        private val markedLogins = HashMap<String, Int>()

        override fun onConnect(connection: Connection) = listener.onConnect(
            object : Connection by connection {
                override fun send(message: String) {
                    val commandStart = message.indexOf(':') + 1

                    if (message.startsWith(START_COMMAND, commandStart)) {
                        logins[message.substringBefore(':')] = login
                    }

                    // Giving up on a change, Simperium asks the server for the note.
                    if (!message.startsWith(MARKER_REQUEST, commandStart)) {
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
                    if (markedLogins.put(channel, channelLogin) != channelLogin) {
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
        private const val MARKER_REQUEST = "e:$MARKER_KEY_PREFIX"
        private const val START_COMMAND = "init:"
    }
}
