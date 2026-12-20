package com.automattic.simplenote

import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import com.simperium.client.BucketSchema
import com.simperium.client.ClientFactory
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Syncable
import com.simperium.storage.StorageProvider
import com.simperium.storage.StorageProvider.BucketStore
import java.util.concurrent.Executor
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Keeps Simperium's background writes from outliving the login they were made in. Bucket.sync and Bucket.remove hand
 * a write to a pool of threads, and Bucket.reset, which empties the bucket on logout, doesn't cancel the ones still
 * waiting. They would store the old account's notes again, where the next account sees them.
 *
 * Waiting for them could block the screen for many seconds, so they still run, but write nothing. Only the pool's
 * tasks are guarded: what other threads write during a logout is written as before.
 */
@Singleton
class BackgroundWrites @Inject constructor() {
    private class DiscardedWriteException : RuntimeException("Discarded a write from before the logout")

    /** A task in the pool, and the login it was handed over in. */
    private class Task(val login: Int) {
        var isDownload = false
    }

    private val lock = ReentrantReadWriteLock()

    @Volatile
    private var login = 0

    // The task that runs on this thread.
    private val currentTask = ThreadLocal<Task>()

    /** Runs [reset], which empties the buckets, and discards every write handed to the pool before it ends. */
    fun discardDuring(reset: () -> Unit) = lock.write {
        try {
            reset()
        } finally {
            login++
        }
    }

    /** [client] with a pool and stores that take part in this. */
    fun guard(client: ClientFactory): ClientFactory = object : ClientFactory by client {
        override fun buildExecutor(): Executor = guard(client.buildExecutor())

        override fun buildStorageProvider(): StorageProvider = guard(client.buildStorageProvider())

        override fun buildGhostStorageProvider(): GhostStorageProvider = guard(client.buildGhostStorageProvider())
    }

    internal fun guard(executor: Executor) = Executor { runnable ->
        // What a task hands over belongs to the task's login.
        val task = Task(currentTask.get()?.login ?: login)

        executor.execute {
            currentTask.set(task)
            try {
                runnable.run()
            } catch (_: DiscardedWriteException) {
                // Simperium's task has released its lock on the note.
            } finally {
                currentTask.remove()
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

        // The last of them stores the version it downloaded. The next login would then download only later changes.
        override fun setChangeVersion(bucket: Bucket<*>?, version: String?) {
            currentTask.get()?.isDownload = true
            writeUnlessLoggedOut { ghosts.setChangeVersion(bucket, version) }
        }
    }

    private fun guard(stores: StorageProvider) = object : StorageProvider {
        override fun <T : Syncable> createStore(name: String?, schema: BucketSchema<T>?): BucketStore<T> =
            guard(stores.createStore(name, schema))
    }

    private fun writeUnlessLoggedOut(onLocalChangeDiscarded: () -> Unit = {}, write: () -> Unit) {
        val task = currentTask.get()

        if (task == null) {
            write()
            return
        }

        // A logout waits for the writes that have started, so that it empties the bucket after them.
        val isWritten = lock.read {
            (task.login == login).also { isCurrent -> if (isCurrent) write() }
        }

        if (!isWritten && !task.isDownload) {
            onLocalChangeDiscarded()
        }
    }

    // Throwing skips the rest of Bucket.sync's task: queueing the change to be sent, and reporting it to listeners.
    private fun endLocalChange(note: Syncable): Nothing {
        (note as? Note)?.onWriteDiscarded()
        throw DiscardedWriteException()
    }
}
