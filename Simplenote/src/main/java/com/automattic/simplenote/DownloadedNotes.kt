package com.automattic.simplenote

import android.database.sqlite.SQLiteDatabase
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteWriteQueue
import com.automattic.simplenote.models.content
import com.automattic.simplenote.models.newNoteLike
import com.automattic.simplenote.models.nullIfTooLong
import com.simperium.client.Bucket
import com.simperium.client.Ghost
import com.simperium.client.GhostMissingException
import com.simperium.client.GhostStorageProvider
import com.simperium.storage.StorageProvider.BucketStore
import com.simperium.util.JSONDiff
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Stores the notes that a download of all of them brings, with what was done to them here. The synced copy, the row
 * and a note of its own for a text that clashes go in one commit, so that nothing comes between them. The stores are
 * Simperium's own, which take no locks.
 */
internal class DownloadedNotes(
    private val database: SQLiteDatabase,
    private val ghosts: GhostStorageProvider,
    private val rows: BucketStore<Note>,
) {
    /** What to send and report, which waits for the commit. [copy] is the key of the note made for a clash. */
    class Stored(val key: String, val hadRow: Boolean, val isEdited: Boolean, val copy: String?)

    private class Replaced(val version: Int, val properties: JSONObject)

    // What each row had that a download replaced, for the saves made from it that are still to be stored.
    private val replaced = ConcurrentHashMap<String, Replaced>()

    fun forget(key: String) {
        replaced.remove(key)
    }

    fun clear() = replaced.clear()

    /**
     * Null if the row is at the version of [ghost] by now. An older one than the synced copy's is of a server that has
     * gone back, and is stored. [note] is the server's, as Simperium built it. [isSent] says that a change of the note
     * was sent and has no answer, so that the server can have it.
     */
    fun store(notes: Bucket<Note>, note: Note, ghost: Ghost, isSent: Boolean): Stored? = inOneCommit {
        val key = ghost.simperiumKey
        val synced = try {
            ghosts.getGhost(notes, key)
        } catch (_: GhostMissingException) {
            null
        }
        val row = read(notes, key)

        if (row != null && synced?.version == ghost.version) {
            null
        } else {
            val server = Ghost(key, ghost.version, note.diffableValue)
            // The welcome note is made anew at each first start, and never synced.
            val isWelcome = key == NotesActivityStreams.WELCOME_NOTE_KEY && (synced?.version ?: 0) == 0
            var copy: String? = null
            var stored = note

            if (row != null && !isWelcome) {
                val before = synced ?: Ghost(key)
                replaced[key] = Replaced(ghost.version, JSONObject(row.diffableValue.toString()))
                // Text that was added here and that the server has as it is would be added to it a second time.
                if (isSent && row.content.contains(before.content) && server.content.contains(row.content)) {
                    row.content = server.content
                }
                val (merged, made) = merge(notes, row, before, server)
                stored = note.copyOnto(ghost, merged)
                copy = made
            }

            ghosts.saveGhost(notes, ghost)
            save(notes, stored)
            Stored(key, row != null, !JSONDiff.equals(stored.diffableValue, server.diffableValue), copy)
        }
    }

    /** Whether [note] was saved from a row that a download has replaced since. */
    fun isOvertaken(note: Note): Boolean =
        replaced[note.simperiumKey]?.let { note.savedFromVersion < it.version } == true

    /** Puts on the row what [note] changed, in place of storing it. Returns the key of the note made for a clash. */
    fun storeOvertaken(notes: Bucket<Note>, note: Note): String? {
        val key = note.simperiumKey
        val before = replaced[key] ?: return null
        val copy = inOneCommit {
            val row = read(notes, key) ?: note
            val onto = Ghost(key, before.version, row.diffableValue)
            val (merged, made) = merge(notes, note, Ghost(key, before.version, before.properties), onto)
            save(notes, note.copyOnto(onto, merged))
            made
        }
        // The next save that waits was made from this one.
        replaced[key] = Replaced(before.version, JSONObject(note.diffableValue.toString()))
        return copy
    }

    private fun merge(notes: Bucket<Note>, note: Note, before: Ghost, onto: Ghost): Pair<JSONObject, String?> {
        val (properties, isClash) = NoteWriteQueue.merged(notes.schema as Note.Schema, note, before, onto)
        if (!isClash || note.content.isBlank()) return properties to null

        // The same for the same clash.
        val name = "${note.simperiumKey}/${before.content}/${note.content}"
        val key = UUID.nameUUIDFromBytes(name.toByteArray()).toString().replace("-", "")
        if (read(notes, key) != null) return properties to null

        // Not with Bucket.newObject, which writes through the guarded store.
        val copy = notes.schema.buildWithDefaults(key, JSONObject())
        copy.bucket = notes
        ghosts.saveGhost(notes, Ghost(key))
        save(notes, notes.newNoteLike(note, note.content, copy))
        return properties to key
    }

    private fun save(notes: Bucket<Note>, note: Note) =
        rows.save(note, note.simperiumKey, note.diffableValue.toString(), notes.schema.indexesFor(note))

    // Null also for a row too long to read, which is replaced as Simperium would.
    private fun read(notes: Bucket<Note>, key: String): Note? = nullIfTooLong {
        val query = "SELECT data FROM objects WHERE bucket = ? AND key = ?"
        database.rawQuery(query, arrayOf(notes.name, key)).use {
            if (it.moveToFirst()) notes.schema.buildWithDefaults(key, JSONObject(it.getString(0))) else null
        }
    }

    private fun <T> inOneCommit(write: () -> T): T {
        database.beginTransaction()
        try {
            val result = write()
            database.setTransactionSuccessful()
            return result
        } finally {
            // SQLite can have rolled it back by itself when there is no room.
            if (database.inTransaction()) database.endTransaction()
        }
    }
}
