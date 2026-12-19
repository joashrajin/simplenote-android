package com.automattic.simplenote.models

import android.util.Log
import com.simperium.client.Bucket
import com.simperium.client.Bucket.ChangeType
import com.simperium.client.BucketObjectMissingException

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

    private val lock = Any()
    private val writes = HashMap<String, Writes>()
    private val deletedKeys = HashSet<String>()

    /** A copy of the newest save of [key] that isn't stored yet, or null if the bucket's copy is the newest. */
    fun newest(key: String): Note? = synchronized(lock) { writes[key]?.newest }?.copy()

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
            val pending = writes[key]
            deletedKeys.add(key)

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
        synchronized(lock) { deletedKeys.remove(key) }
    }

    override fun onSaveObject(bucket: Bucket<Note>?, note: Note?) = onReported(note, isDelete = false)

    override fun onDeleteObject(bucket: Bucket<Note>?, note: Note?) = onReported(note, isDelete = true)

    /**
     * [note] is the stored copy that a change from another device is about to be merged into. The bucket reports a save
     * some time after storing it. If that copy is already the save handed over, the merged one will be newer.
     */
    override fun onBeforeUpdateObject(bucket: Bucket<Note>?, note: Note?) {
        val key = note?.simperiumKey ?: return
        val handedOver = synchronized(lock) { writes[key]?.newest.takeIf { it === writes[key]?.handedOver } } ?: return

        if (handedOver.hasSameProperties(note)) {
            synchronized(lock) {
                writes[key]?.let { if (it.newest === handedOver) it.newest = null }
            }
        }
    }

    override fun onNetworkChange(bucket: Bucket<Note>?, type: ChangeType?, key: String?) {
        synchronized(lock) {
            when (type) {
                ChangeType.REMOVE -> writes[key]?.newest = null
                // Another device brought the note back. A delete still on its way removes it again.
                ChangeType.INSERT, ChangeType.MODIFY ->
                    if (writes[key]?.isDeletePending != true) {
                        deletedKeys.remove(key)
                    }
                ChangeType.RESET -> {
                    // Logging out: what still waits belongs to the account that is gone.
                    writes.values.forEach {
                        it.newest = null
                        it.waitingDelete = null
                    }
                    deletedKeys.clear()
                }
                else -> Unit
            }
        }
    }

    private fun onReported(note: Note?, isDelete: Boolean) {
        val key = note?.simperiumKey ?: return
        val next = synchronized(lock) {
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

/** [note]'s newest saved copy, which can be newer than [note]. A note the bucket can't get is returned as it is. */
fun Bucket<Note>.getNewest(note: Note): Note = try {
    getNewest(note.simperiumKey)
} catch (_: BucketObjectMissingException) {
    note
}

/**
 * The notes of every row that [isWanted]. Read them all before changing any: a stored change can take a note out of the
 * query, and the cursor fails when it then loads rows that no longer exist.
 */
fun Bucket.ObjectCursor<Note>.readAll(isWanted: (Note) -> Boolean = { true }): List<Note> = buildList {
    while (moveToNext()) {
        val note = getObject()

        if (isWanted(note)) {
            add(note)
        }
    }
}

/** The note's newest save if the bucket hasn't stored it yet, or null. */
fun Bucket<Note>.getUnstored(key: String?): Note? = key?.let { (schema as? Note.Schema)?.writeQueue?.newest(it) }
