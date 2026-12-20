package com.automattic.simplenote

import com.automattic.simplenote.models.Note
import com.simperium.client.Bucket
import java.util.IdentityHashMap

/**
 * The saves an editor handed to its notes bucket that the bucket hasn't stored yet. Bucket.sync stores on a
 * background executor it shares with index and ghost work, which can lag during a large sync. Until a save is
 * stored, the bucket returns the copy from before it, which the editor must not read as a change made elsewhere.
 *
 * Add it as the bucket's save listener: the bucket reports each save on its executor once stored, and [onStored]
 * runs there when the last pending save of a note is stored. Thread-safe.
 */
class PendingNoteSaves(private val onStored: (key: String) -> Unit) : Bucket.OnSaveObjectListener<Note> {
    // The bucket reports the instance it was handed, so a save is matched by identity.
    private val pending = IdentityHashMap<Note, Int>()
    private var changeCount = 0L

    /** Changes whenever a save is handed over or stored, so a reader can tell whether one happened meanwhile. */
    val generation: Long
        get() = synchronized(pending) { changeCount }

    fun save(note: Note) {
        // Bucket.sync reports only a save that differs from the note's ghost, so only that one is waited for.
        val isReported = note.isModified == true

        if (isReported) {
            count(note, 1)
        }

        try {
            note.save()
        } catch (exception: RuntimeException) {
            if (isReported) {
                count(note, -1)
            }
            throw exception
        }
    }

    fun hasPending(key: String?): Boolean = synchronized(pending) {
        pending.keys.any { it.simperiumKey == key }
    }

    override fun onSaveObject(bucket: Bucket<Note>?, note: Note?) {
        if (note == null) {
            return
        }

        val storedKey = synchronized(pending) {
            if (!pending.containsKey(note)) {
                return
            }

            count(note, -1)
            note.simperiumKey.takeUnless { hasPending(it) }
        }

        storedKey?.let(onStored)
    }

    private fun count(note: Note, change: Int) = synchronized(pending) {
        val count = (pending[note] ?: 0) + change

        if (count > 0) {
            pending[note] = count
        } else {
            pending.remove(note)
        }

        changeCount++
    }
}
