package com.automattic.simplenote

import android.annotation.SuppressLint
import android.content.Context
import com.automattic.simplenote.models.Account
import com.automattic.simplenote.models.ChangeThreadWrites
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteCountIndexer
import com.automattic.simplenote.models.NoteTagger
import com.automattic.simplenote.models.NoteWriteQueue
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Tag
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.BucketNameInvalid
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Owns the Simperium bucket graph. One constructor reproduces the wiring order the buckets had in
 * [Simplenote.onCreate], which the cross-bucket listeners make order-sensitive — the notes bucket
 * must exist before the tag schema indexes it, and the NoteTagger can only be registered once the
 * tags bucket exists — so the bidirectional notes/tags wiring can never be split across providers.
 * Construction must happen on the main thread before any activity, worker, or widget code runs;
 * Hilt guarantees this by injecting the holder into [Simplenote] at the top of its onCreate.
 */
class SimperiumBuckets internal constructor(
    context: Context,
    simperium: Simperium,
    restoredKeys: (bucketName: String) -> Set<String>,
    changeThreadWrites: ChangeThreadWrites? = null,
    private val persistenceExecutor: ScheduledExecutorService,
    private val ownsExecutor: Boolean,
    debounceMillis: Long,
    maxBatchSize: Int,
) {
    constructor(
        context: Context,
        simperium: Simperium,
        restoredKeys: (bucketName: String) -> Set<String> = { emptySet() },
        changeThreadWrites: ChangeThreadWrites? = null,
    ) : this(
        context = context,
        simperium = simperium,
        restoredKeys = restoredKeys,
        changeThreadWrites = changeThreadWrites,
        persistenceExecutor = defaultPersistenceExecutor(),
        ownsExecutor = true,
        debounceMillis = DEFAULT_FLUSH_DEBOUNCE_MILLIS,
        maxBatchSize = DEFAULT_MAX_BATCH_SIZE,
    )

    val noteSyncTimes: SyncTimes<Note>
    val notes: Bucket<Note>
    val tags: Bucket<Tag>
    val preferences: Bucket<Preferences>
    val account: Bucket<Account>

    private val syncTimePersister: SyncTimePersister
    private val loadFuture: Future<*>

    init {
        syncTimePersister = SyncTimePersister(
            context = context,
            executor = persistenceExecutor,
            debounceMillis = debounceMillis,
            maxBatchSize = maxBatchSize,
        )
        noteSyncTimes = SyncTimes(awaitingAsyncLoad = true)

        try {
            val noteSchema = Note.Schema()
            notes = simperium.bucket(noteSchema)
            NoteWriteQueue.attachTo(notes, noteSchema, changeThreadWrites)
            notes.addListener(noteSyncTimes.bucketListener)
            // Simperium restores its queue while it builds the bucket, before anything listens to it.
            val unsent = restoredKeys(Note.BUCKET_NAME)
            if (unsent.isNotEmpty()) noteSyncTimes.bucketListener.onLocalQueueChange(notes, unsent)
            // After the restored keys, which change no sync time, so that nothing is written for them.
            noteSyncTimes.setPersistence(syncTimePersister)
            loadFuture = syncTimePersister.loadAsync(noteSyncTimes::mergeLoadedSyncTimes)
            val tagSchema = Tag.Schema()
            tagSchema.addIndex(NoteCountIndexer(notes))
            tags = simperium.bucket(tagSchema)
            preferences = simperium.bucket(Preferences.Schema())
            account = simperium.bucket(Account.Schema())
            // Every time a note changes or is deleted we need to reindex the tag counts
            notes.addListener(NoteTagger(tags))
        } catch (e: BucketNameInvalid) {
            if (ownsExecutor) {
                persistenceExecutor.shutdownNow()
            }
            throw RuntimeException("Could not create bucket", e)
        }
    }

    fun flushSyncTimes() {
        syncTimePersister.flushAsync()
    }

    internal fun awaitSyncTimesLoad() {
        loadFuture.get()
    }

    internal fun flushSyncTimesAndAwait() {
        syncTimePersister.flushAsync().get()
    }

    internal fun close() {
        if (ownsExecutor) {
            persistenceExecutor.shutdown()
        }
    }

    /** Coalesced, off-main-thread persistence for note sync times. */
    private class SyncTimePersister(
        private val context: Context,
        private val executor: ScheduledExecutorService,
        private val debounceMillis: Long,
        private val maxBatchSize: Int,
    ) : SyncTimes.SyncTimePersistence {
        private val preferences by lazy {
            context.getSharedPreferences(Simplenote.SYNC_TIME_PREFERENCES, Context.MODE_PRIVATE)
        }

        private val lock = Any()
        private val pendingChanges = HashMap<String, Long?>()
        private var scheduledFlush: ScheduledFuture<*>? = null
        private var immediateFlushQueued = false
        private var generation = 0L

        fun loadAsync(onLoaded: (Map<String, Long>) -> Unit): Future<*> = try {
            executor.submit {
                onLoaded(load())
            }
        } catch (_: RejectedExecutionException) {
            COMPLETED_FUTURE
        }

        fun load(): Map<String, Long> {
            val syncTimes = HashMap<String, Long>()
            for ((entityId, value) in preferences.all) {
                if (value is Long) {
                    syncTimes[entityId] = value
                }
            }
            return syncTimes
        }

        override fun onTimestampUpdated(entityId: String, timeInMillis: Long) {
            enqueueChange(entityId, timeInMillis)
        }

        override fun onTimestampRemoved(entityId: String) {
            enqueueChange(entityId, null)
        }

        override fun onReset() {
            synchronized(lock) {
                generation += 1L
                pendingChanges.clear()
                scheduledFlush?.cancel(false)
                scheduledFlush = null
                immediateFlushQueued = false
            }
        }

        fun flushAsync(): Future<*> {
            val shouldSubmitFlush: Boolean
            synchronized(lock) {
                scheduledFlush?.cancel(false)
                scheduledFlush = null
                shouldSubmitFlush = pendingChanges.isNotEmpty()
                if (shouldSubmitFlush) {
                    immediateFlushQueued = true
                }
            }
            return try {
                if (shouldSubmitFlush) {
                    executor.submit(::flushPendingChanges)
                } else {
                    executor.submit {}
                }
            } catch (_: RejectedExecutionException) {
                COMPLETED_FUTURE
            }
        }

        private fun enqueueChange(entityId: String, timeInMillis: Long?) {
            val shouldSubmitImmediate: Boolean
            synchronized(lock) {
                pendingChanges[entityId] = timeInMillis
                if (pendingChanges.size >= maxBatchSize) {
                    scheduledFlush?.cancel(false)
                    scheduledFlush = null
                    shouldSubmitImmediate = !immediateFlushQueued
                    if (shouldSubmitImmediate) {
                        immediateFlushQueued = true
                    }
                } else {
                    shouldSubmitImmediate = false
                    if (!immediateFlushQueued && (scheduledFlush == null || scheduledFlush?.isDone == true)) {
                        scheduledFlush = try {
                            executor.schedule(::flushPendingChanges, debounceMillis, TimeUnit.MILLISECONDS)
                        } catch (_: RejectedExecutionException) {
                            null
                        }
                    }
                }
            }
            if (shouldSubmitImmediate) {
                try {
                    executor.submit(::flushPendingChanges)
                } catch (_: RejectedExecutionException) {
                    synchronized(lock) {
                        immediateFlushQueued = false
                    }
                }
            }
        }

        // Runs exclusively on the dedicated background executor to avoid QueuedWork stalls on lifecycle transitions.
        @SuppressLint("ApplySharedPref")
        private fun flushPendingChanges() {
            val batch: Map<String, Long?>
            val batchGeneration: Long
            synchronized(lock) {
                scheduledFlush = null
                immediateFlushQueued = false
                if (pendingChanges.isEmpty()) {
                    return
                }
                batch = HashMap(pendingChanges)
                batchGeneration = generation
                pendingChanges.clear()
            }

            synchronized(lock) {
                if (generation != batchGeneration) {
                    return
                }
            }

            val editor = preferences.edit()
            for ((entityId, timeInMillis) in batch) {
                if (timeInMillis != null) {
                    editor.putLong(entityId, timeInMillis)
                } else {
                    editor.remove(entityId)
                }
            }
            editor.commit()
        }
    }

    companion object {
        internal const val DEFAULT_FLUSH_DEBOUNCE_MILLIS = 500L
        internal const val DEFAULT_MAX_BATCH_SIZE = 500

        private val COMPLETED_FUTURE: Future<*> = FutureTask {}.apply { run() }

        private fun defaultPersistenceExecutor(): ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "sync-time-persister").apply {
                    isDaemon = true
                }
            }
    }
}
