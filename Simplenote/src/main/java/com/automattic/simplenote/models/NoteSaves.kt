package com.automattic.simplenote.models

/**
 * For saving a whole note that was read a moment before. [Note.save] holds this object's lock, and marks each [Watch]
 * on its note. The editor's save also holds it from its read of the note to its save, and a change of one property
 * from its look at its watch to its own save, so that neither undoes the other.
 */
internal object NoteSaves {
    class Watch(val key: String) {
        var isSaved = false
    }

    // Only those of the changes under way.
    private val watches = ArrayList<Watch>()

    @Synchronized
    fun watch(key: String) = Watch(key).also { watches.add(it) }

    @Synchronized
    fun end(watch: Watch) = watches.remove(watch)

    @Synchronized
    fun saved(key: String) = watches.forEach { if (it.key == key) it.isSaved = true }
}
