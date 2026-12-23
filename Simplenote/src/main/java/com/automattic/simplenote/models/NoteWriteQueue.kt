package com.automattic.simplenote.models

import android.database.sqlite.SQLiteException
import android.util.Log
import com.simperium.client.Bucket
import com.simperium.client.Bucket.ChangeType
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Query
import java.util.concurrent.CancellationException

/**
 * Stores the saves and deletes of each note one at a time and in order. Bucket.sync and Bucket.remove run on a pool
 * of threads, so two writes of one note handed over together can be stored in reverse, and a read straight after a
 * save can still return the copy from before it.
 *
 * [Note.save] and [Note.delete] come here for every note of a bucket [attachTo] was called for. The bucket gets a
 * note's next write once it reports the last one; saves made meanwhile become one. [newest] is the saved copy that
 * isn't stored yet. Thread-safe. The bucket is never called with the lock held.
 */
class NoteWriteQueue private constructor(private val bucket: Bucket<Note>) :
    Bucket.OnSaveObjectListener<Note>,
    Bucket.OnDeleteObjectListener<Note>,
    Bucket.OnBeforeUpdateObjectListener<Note>,
    Bucket.OnNetworkChangeListener<Note> {

    /** [handedOver] is the write the bucket hasn't reported yet, a save unless [isDelete]. */
    private class Writes(val handedOver: Note, val isDelete: Boolean) {
        // The newest save, which is handedOver itself when none waits. Null once the bucket's copy is newer, or the
        // note is deleted and not created again.
        var newest: Note? = null
        var waitingDelete: Note? = null

        val isDeletePending: Boolean
            get() = isDelete || waitingDelete != null
    }

    internal class BulkChangeTracker {
        val mutatedKeys = HashSet<String>()
        var allKeysInvalidated = false
    }

    private val lock = Any()
    private val writes = HashMap<String, Writes>()
    private val deletedKeys = HashSet<String>()
    private val activeTrackers = ArrayList<BulkChangeTracker>()

    // Deleted before the bucket downloaded its index, which can store a note again without a report.
    private val keysBeforeIndex = HashSet<String>()

    /** How often the bucket was emptied, which logging out does. */
    @Volatile
    internal var resetCount = 0
        private set

    /** A copy of the newest save of [key] that isn't stored yet, or null if the bucket's copy is the newest. */
    fun newest(key: String): Note? = synchronized(lock) { writes[key]?.newest }?.copy()

    /** Copies of the saves that aren't stored yet, the newest of each note. */
    internal fun allNewest(): List<Note> =
        synchronized(lock) { writes.values.mapNotNull { it.newest } }.map { it.copy() }

    /** Whether a change to a note isn't stored yet, so that the bucket can't tell it has to be synced. */
    internal fun hasUnstoredChanges(): Boolean = synchronized(lock) {
        writes.values.any { it.isDeletePending || it.newest?.isSaveWithNothingToSync == false }
    }

    /** Whether [key] was deleted here and can't have come back. False when that isn't certain. */
    internal fun hasDeleted(key: String): Boolean =
        synchronized(lock) { key in deletedKeys && key !in keysBeforeIndex }

    internal fun startTrackingChanges(): BulkChangeTracker = BulkChangeTracker().also { tracker ->
        synchronized(lock) { activeTrackers.add(tracker) }
    }

    internal fun stopTrackingChanges(tracker: BulkChangeTracker) {
        synchronized(lock) { activeTrackers.remove(tracker) }
    }

    internal fun needsRefresh(tracker: BulkChangeTracker, key: String, fromUnstored: Boolean): Boolean =
        synchronized(lock) {
            tracker.allKeysInvalidated ||
                key in tracker.mutatedKeys ||
                key in deletedKeys ||
                (!fromUnstored && key in writes)
        }

    // Call with the lock held.
    private fun recordKeyMutation(key: String) {
        for (i in activeTrackers.indices) {
            activeTrackers[i].mutatedKeys.add(key)
        }
    }

    // Call with the lock held.
    private fun invalidateAllTrackers() {
        for (i in activeTrackers.indices) {
            activeTrackers[i].allKeysInvalidated = true
        }
    }

    internal fun save(note: Note) {
        val key = note.simperiumKey

        if (isDeleted(key)) {
            Log.w(TAG, "Dropped a save of a deleted note")
            return
        }

        // The caller can keep changing its note, so the bucket gets a copy of what was saved.
        val saved = note.copyForQueue()
        val isNext = synchronized(lock) {
            if (key in deletedKeys) {
                // Deleted since the check above.
                return
            }

            recordKeyMutation(key)
            val pending = writes[key]

            if (pending == null) {
                writes[key] = Writes(saved, isDelete = false).apply { newest = saved }
            } else {
                pending.newest = saved
            }

            pending == null
        }

        if (isNext) {
            handOver(saved, isDelete = false)
        }
    }

    internal fun delete(note: Note) {
        val key = note.simperiumKey
        val isNext = synchronized(lock) {
            recordKeyMutation(key)
            val pending = writes[key]
            deletedKeys.add(key)
            keysBeforeIndex.remove(key)

            if (pending == null) {
                writes[key] = Writes(note, isDelete = true)
            } else {
                pending.newest = null
                pending.waitingDelete = note
            }

            pending == null
        }

        if (isNext) {
            handOver(note, isDelete = true)
        }
    }

    /** A new note can have the key of a deleted one. Its saves wait for the delete. */
    internal fun onCreated(key: String) {
        synchronized(lock) {
            recordKeyMutation(key)
            deletedKeys.remove(key)
        }
    }

    override fun onSaveObject(bucket: Bucket<Note>?, note: Note?) = onReported(note, isDelete = false)

    override fun onDeleteObject(bucket: Bucket<Note>?, note: Note?) = onReported(note, isDelete = true)

    /**
     * [note] is the stored copy that a change from another device is about to be merged into. The bucket reports a save
     * some time after storing it. If that copy is already the save handed over, the merged one will be newer.
     */
    override fun onBeforeUpdateObject(bucket: Bucket<Note>?, note: Note?) {
        val key = note?.simperiumKey ?: return
        val handedOver = synchronized(lock) {
            recordKeyMutation(key)
            writes[key]?.newest.takeIf { it === writes[key]?.handedOver }
        } ?: return

        if (handedOver.hasSameProperties(note)) {
            synchronized(lock) {
                writes[key]?.let { if (it.newest === handedOver) it.newest = null }
            }
        }
    }

    override fun onNetworkChange(bucket: Bucket<Note>?, type: ChangeType?, key: String?) {
        synchronized(lock) {
            when (type) {
                ChangeType.REMOVE -> {
                    if (key != null) recordKeyMutation(key)
                    writes[key]?.newest = null
                }
                // Another device brought the note back. A delete still on its way removes it again.
                ChangeType.INSERT, ChangeType.MODIFY -> {
                    if (key != null) recordKeyMutation(key)
                    if (writes[key]?.isDeletePending != true) {
                        deletedKeys.remove(key)
                    }
                }
                ChangeType.RESET -> {
                    resetCount++
                    invalidateAllTrackers()
                    // Logging out: these belong to the account that is gone, and the bucket won't report the ones it
                    // has, which BackgroundWrites discards.
                    writes.clear()
                    deletedKeys.clear()
                    keysBeforeIndex.clear()
                }
                ChangeType.INDEX -> {
                    invalidateAllTrackers()
                    keysBeforeIndex.addAll(deletedKeys)
                }
                else -> Unit
            }
        }
    }

    /** [note] was saved or deleted while the bucket was being emptied, which can be after its [ChangeType.RESET]. */
    internal fun onDiscarded(note: Note) {
        synchronized(lock) {
            recordKeyMutation(note.simperiumKey)
            if (writes[note.simperiumKey]?.handedOver === note) {
                writes.remove(note.simperiumKey)
            }
        }
    }

    private fun onReported(note: Note?, isDelete: Boolean) {
        val key = note?.simperiumKey ?: return
        val next = synchronized(lock) {
            recordKeyMutation(key)
            val pending = writes[key]

            if (pending == null || pending.handedOver !== note || pending.isDelete != isDelete) {
                return
            }

            takeNext(key, pending)
        }

        if (next != null) {
            handOver(next.handedOver, next.isDelete)
        }
    }

    // Call with the lock held.
    private fun takeNext(key: String, pending: Writes): Writes? {
        val delete = pending.waitingDelete
        val save = pending.newest.takeIf { it !== pending.handedOver }
        val next = when {
            delete != null -> Writes(delete, isDelete = true).apply { newest = pending.newest }
            save != null -> Writes(save, isDelete = false).apply { newest = save }
            else -> null
        }

        if (next == null) {
            writes.remove(key)
        } else {
            writes[key] = next
        }

        return next
    }

    private fun handOver(note: Note, isDelete: Boolean) {
        try {
            if (isDelete) {
                bucket.remove(note)
            } else {
                bucket.sync(note)
            }
        } catch (exception: RuntimeException) {
            // The bucket won't report this write, and the note's later ones must not wait for it.
            synchronized(lock) { writes.remove(note.simperiumKey) }
            throw exception
        }
    }

    // A deleted note can also come back without a report, when the bucket downloads its index. Then it is stored again.
    private fun isDeleted(key: String): Boolean {
        val isRemovalPending = synchronized(lock) {
            if (key !in deletedKeys) {
                return false
            }

            writes[key]?.isDeletePending == true
        }

        if (isRemovalPending || !isStored(key)) {
            return true
        }

        return synchronized(lock) {
            // It may have been deleted again during the read.
            val isDeletedAgain = writes[key]?.isDeletePending == true
            if (!isDeletedAgain) {
                deletedKeys.remove(key)
            }
            isDeletedAgain
        }
    }

    private fun isStored(key: String) = try {
        bucket.get(key) != null
    } catch (_: BucketObjectMissingException) {
        false
    }

    companion object {
        private const val TAG = "NoteWriteQueue"

        /** Sends every later save and delete of [bucket]'s notes through a queue. [schema] must be the bucket's. */
        fun attachTo(bucket: Bucket<Note>, schema: Note.Schema) {
            val queue = NoteWriteQueue(bucket)
            bucket.addOnSaveObjectListener(queue)
            bucket.addOnDeleteObjectListener(queue)
            bucket.addOnBeforeUpdateObjectListener(queue)
            bucket.addOnNetworkChangeListener(queue)
            schema.writeQueue = queue
        }
    }
}

/** The note's newest saved copy, stored or not. */
@Throws(BucketObjectMissingException::class)
fun Bucket<Note>.getNewest(key: String): Note = getUnstored(key) ?: get(key)

/** Whether [isWanted] is true for a note the query finds, or for one since a save that isn't stored yet. */
fun Bucket<Note>.anyNote(query: Query<Note>, isWanted: (Note) -> Boolean): Boolean {
    // Before the query, so that a save stored in between is in one of the two.
    val unstored = (schema as? Note.Schema)?.writeQueue?.allNewest().orEmpty()
    return unstored.any(isWanted) || query.anyMatch(isWanted)
}

/** How often the bucket was emptied, which logging out does. */
val Bucket<Note>.resetCount: Int
    get() = (schema as? Note.Schema)?.writeQueue?.resetCount ?: 0

/**
 * Calls [change] with the newest saved copy of every note the query finds that [isWanted], and with
 * [includeUnstored] also of those that are only wanted since a save that isn't stored yet. The notes are all read
 * before the first change, which can take a note out of the query. A note deleted meanwhile is skipped, and so is one
 * that isn't [isStillWanted] just before its change. Returns false if the bucket was emptied meanwhile: the notes left
 * belong to the account that is gone.
 */
fun Bucket<Note>.changeNotes(
    query: Query<Note>,
    includeUnstored: Boolean,
    isWanted: (Note) -> Boolean,
    isStillWanted: (Note) -> Boolean = isWanted,
    change: (Note) -> Unit,
): Boolean {
    val queue = (schema as? Note.Schema)?.writeQueue
    val resetCount = queue?.resetCount
    val tracker = queue?.startTrackingChanges()
    try {
        // Before the query, so that a save stored in between is in one of the two.
        val unstored = if (includeUnstored) queue?.allNewest().orEmpty().filter(isWanted) else emptyList()
        val unstoredKeys = if (unstored.isEmpty()) {
            emptySet()
        } else {
            unstored.mapTo(HashSet(unstored.size)) { it.simperiumKey }
        }
        val notes = (unstored + query.readAll(isWanted)).distinctBy { it.simperiumKey }
        // The bucket finds these in a query but can't get them, so they are no sign of a deleted note.
        val keysWithoutGhost = notes.filter { it.isNew && !containsKey(it.simperiumKey) }.map { it.simperiumKey }.toSet()

        for (note in notes) {
            if (queue?.resetCount != resetCount) {
                return false
            }

            val key = note.simperiumKey
            val needsRefresh = queue == null || tracker == null ||
                queue.needsRefresh(tracker, key, fromUnstored = key in unstoredKeys)
            val newest = if (needsRefresh) {
                try {
                    getNewest(key)
                } catch (_: BucketObjectMissingException) {
                    note.takeIf { key in keysWithoutGhost }
                }
            } else {
                note
            }

            // What was saved since the read can have made the note unwanted.
            newest?.takeIf(isStillWanted)?.let(change)
        }

        return queue?.resetCount == resetCount
    } finally {
        if (queue != null && tracker != null) {
            queue.stopTrackingChanges(tracker)
        }
    }
}

/** Whether any row of the query matches [isWanted], stopping on the first match. */
private fun Query<Note>.anyMatch(isWanted: (Note) -> Boolean): Boolean = readAgainWhileRowsChange {
    execute().use { cursor ->
        while (cursor.moveToNext()) {
            if (isWanted(cursor.getObject())) {
                return@use true
            }
        }
        false
    }
}

/** The notes of every row that [isWanted]. */
private fun Query<Note>.readAll(isWanted: (Note) -> Boolean): List<Note> {
    val notes = LinkedHashMap<String, Note>()

    readAgainWhileRowsChange {
        execute().use { cursor ->
            while (cursor.moveToNext()) {
                val note = cursor.getObject()

                if (isWanted(note)) {
                    notes[note.simperiumKey] = note
                }
            }
        }
    }

    return notes.values.toList()
}

/** Calls [read], which must run its query itself, until no other write fails it: see [isCausedByChangedRows]. */
internal fun <T> readAgainWhileRowsChange(read: () -> T): T {
    var attempt = 1

    while (true) {
        try {
            return read()
        } catch (exception: RuntimeException) {
            if (!exception.isCausedByChangedRows() || attempt++ == MAX_READ_ATTEMPTS) {
                throw exception
            }
            Thread.sleep(READ_RETRY_DELAY_MILLIS)
        }
    }
}

/**
 * Whether reading a cursor can have failed because rows left its query. The cursor loads a window of rows at a time
 * by running the query again, and fails on the rows that no longer exist. A new query works once the writes are done.
 */
fun RuntimeException.isCausedByChangedRows(): Boolean =
    this is SQLiteException || this is IllegalStateException && this !is CancellationException

const val READ_RETRY_DELAY_MILLIS = 250L

// Changing thousands of notes can take well over ten seconds.
const val MAX_READ_ATTEMPTS = 120

/** Whether this app deleted the note, stored or not. False when the note can have come back. */
fun Bucket<Note>.hasDeleted(key: String): Boolean = (schema as? Note.Schema)?.writeQueue?.hasDeleted(key) == true

/** Copies of the saves that aren't stored yet, the newest of each note. */
internal fun Bucket<Note>.getAllUnstored(): List<Note> = (schema as? Note.Schema)?.writeQueue?.allNewest().orEmpty()

/** Whether a save or delete of a note isn't stored yet. */
fun Bucket<Note>.hasUnstoredChanges(): Boolean = (schema as? Note.Schema)?.writeQueue?.hasUnstoredChanges() == true

/** The note's newest save if the bucket hasn't stored it yet, or null. */
fun Bucket<Note>.getUnstored(key: String?): Note? = key?.let { (schema as? Note.Schema)?.writeQueue?.newest(it) }
