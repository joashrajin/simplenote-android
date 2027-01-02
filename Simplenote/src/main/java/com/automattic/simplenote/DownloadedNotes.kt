package com.automattic.simplenote

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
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
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Stores the notes that a download of all of them brings, with what was done to them here. The synced copy, the row
 * and a note of its own for a text that clashes go in one commit, so that nothing comes between them. Texts are merged
 * before it, and the commit checks that they were merged from what is still there. The stores are Simperium's own,
 * which take no locks.
 */
internal class DownloadedNotes(
    private val database: SQLiteDatabase,
    private val ghosts: GhostStorageProvider,
    private val rows: BucketStore<Note>,
    private val marks: UnwrittenRows,
) {
    /** What to send and report, which waits for the commit. [copy] is the key of the note made for a clash. */
    class Stored(val key: String, val hadRow: Boolean, val isEdited: Boolean, val copy: String?)

    /** What a save that was made from a replaced row came to. */
    class Overtaken(val copy: String?)

    /** A change that went out and has no answer. [patch] is what it sent, against [version] of the synced copy. */
    class Sent(val patch: JSONObject?, val version: Int)

    /** [isEdited] if a change of the note is still to be sent or answered, or a save to be stored. */
    class Here(val isEdited: Boolean, val sent: List<Sent>)

    private class Replaced(val version: Int, val properties: JSONObject)

    private class Copy(val key: String, val like: Note, val content: String)

    private class Merged(val note: Note, val copy: Copy?)

    // What each row had that a download replaced, for the saves made from it that are still to be stored.
    private val replaced = ConcurrentHashMap<String, Replaced>()

    fun forget(key: String) {
        replaced.remove(key)
    }

    fun clear() = replaced.clear()

    /** The change for [key] that [Stored.isEdited] asked for is queued. */
    fun queued(notes: Bucket<Note>, key: String) = marks.remove(unsent(notes.name), key)

    /**
     * Null if the row is at the version of [ghost] by now. An older one than the synced copy's is of a server that has
     * gone back, and is stored. [note] is the server's, as Simperium built it.
     */
    fun store(notes: Bucket<Note>, note: Note, ghost: Ghost, here: () -> Here): Stored? {
        val key = ghost.simperiumKey

        while (true) {
            val synced = syncedCopy(notes, key)
            val data = rowData(notes, key)
            val row = data?.let { build(notes, key, it) }
            // The synced copy was stored, and the process died before the row was.
            val isBehind = synced != null && marks[notes.name, key] == synced.version
            if (row != null && synced?.version == ghost.version && !isBehind) return null

            // The welcome note is made anew at each first start, and never synced.
            val isWelcome = key == NotesActivityStreams.WELCOME_NOTE_KEY && (synced?.version ?: 0) == 0
            val ours = row?.takeUnless { isWelcome }
            val was = ours?.let { JSONObject(it.diffableValue.toString()) }
            val merged = ours?.let { mergedWithServer(notes, note, ghost, synced, it, isBehind, here()) }
            val stored = merged?.note ?: note
            val isEdited = !JSONDiff.equals(stored.diffableValue, note.diffableValue)

            val result = inOneCommit {
                if (rowData(notes, key) != data || !isSame(syncedCopy(notes, key), synced)) {
                    null
                } else {
                    val copy = merged?.copy?.let { save(notes, it) }
                    ghosts.saveGhost(notes, ghost)
                    save(notes, stored)
                    marks.remove(notes.name, key)
                    val mark = unsent(notes.name)
                    if (isEdited) marks[mark, key] = ghost.version else marks.remove(mark, key)
                    was?.let { replaced[key] = Replaced(ghost.version, it) }
                    Stored(key, row != null, isEdited, copy)
                }
            }
            if (result != null) return result
        }
    }

    /**
     * Stores [note] with [save], or puts what it changed on the row if a download has replaced the one it was made
     * from. Null if [save] did. While a download can come between, which of the two is decided in the commit that
     * writes.
     */
    fun storeSave(notes: Bucket<Note>, note: Note, isDownloading: Boolean, save: () -> Unit): Overtaken? {
        val key = note.simperiumKey
        if (!isDownloading && replaced.isEmpty()) {
            save()
            return null
        }

        while (true) {
            val from = replacedFor(note)

            if (from == null) {
                val wasInTransaction = database.inTransaction()
                try {
                    val isDone = inOneCommit { (replacedFor(note) == null).also { if (it) save() } }
                    if (isDone) return null
                } catch (_: SQLiteException) {
                    // As without a commit around it, which leaves what can be written.
                    if (!wasInTransaction) endTransactions()
                    save()
                    return null
                }
            } else {
                storeOvertaken(notes, note, key, from)?.let { return it }
            }
        }
    }

    private fun replacedFor(note: Note): Replaced? =
        replaced[note.simperiumKey]?.takeIf { note.savedFromVersion < it.version }

    // Null to try again, as something else was stored meanwhile.
    private fun storeOvertaken(notes: Bucket<Note>, note: Note, key: String, from: Replaced): Overtaken? {
        val data = rowData(notes, key)
        val row = data?.let { build(notes, key, it) } ?: note
        val onto = Ghost(key, from.version, row.diffableValue)
        val merged = merge(notes, note, Ghost(key, from.version, from.properties), onto, false)
        // The next save that waits was made from this one.
        val next = Replaced(from.version, JSONObject(note.diffableValue.toString()))

        return inOneCommit {
            if (replacedFor(note) !== from || rowData(notes, key) != data) {
                null
            } else {
                val copy = merged.copy?.let { save(notes, it) }
                save(notes, merged.note)
                replaced[key] = next
                Overtaken(copy)
            }
        }
    }

    // Null to store the server's as it is, which is all there is to do without an edit here.
    private fun mergedWithServer(
        notes: Bucket<Note>,
        server: Note,
        ghost: Ghost,
        synced: Ghost?,
        row: Note,
        isBehind: Boolean,
        here: Here,
    ): Merged? {
        val key = ghost.simperiumKey
        if (!here.isEdited && marks[unsent(notes.name), key] == null) return null

        val before = synced ?: Ghost(key)
        // A row that is behind its synced copy lacks what another device wrote, which a merge would take for removed.
        if (isBehind) {
            if (row.content == server.content || row.content.isBlank()) return null
            return Merged(server, Copy(copyKey(key, before, row), row, row.content))
        }

        val theirs = Ghost(key, ghost.version, server.diffableValue)
        var base = before
        var isUnsure = false

        if (here.sent.isNotEmpty()) {
            val sent = here.sent.lastOrNull { it.version == before.version && it.patch != null }
                ?.let { asSent(before, it) }
            val isTextSent = sent == null || sent.content != before.content
            val isTextThere = sent != null && isTextSent && hasText(theirs.content, before.content, sent.content)

            // What the server has of what was sent must not be added to it again, nor come back once taken back here.
            base = when {
                sent == null -> before
                isTextThere -> sent
                else -> withWhatIsThere(before, sent, theirs)
            }

            if (hasText(theirs.content, base.content, row.content)) {
                row.content = theirs.content
            } else if (isTextSent && !isTextThere) {
                isUnsure = true
            }
        }

        return merge(notes, row, base, theirs, isUnsure)
    }

    private fun asSent(before: Ghost, sent: Sent): Ghost? = runCatching {
        Ghost(before.simperiumKey, before.version, JSONDiff.apply(before.diffableValue, sent.patch))
    }.getOrNull()

    // [before] with what was sent of all but the text, as far as [theirs] has it.
    private fun withWhatIsThere(before: Ghost, sent: Ghost, theirs: Ghost): Ghost {
        val properties = JSONObject(before.diffableValue.toString())

        for (name in sent.diffableValue.keys()) {
            if (name == Note.CONTENT_PROPERTY) continue
            val value = sent.diffableValue.get(name)
            val there = theirs.diffableValue.opt(name) ?: continue

            if (value is JSONArray && there is JSONArray) {
                val entries = entriesThere(properties.optJSONArray(name) ?: JSONArray(), value, there)
                properties.put(name, entries)
            } else if (there.toString() == value.toString()) {
                properties.put(name, value)
            }
        }

        return Ghost(before.simperiumKey, before.version, properties)
    }

    // Entry by entry, as lists are merged.
    private fun entriesThere(before: JSONArray, sent: JSONArray, there: JSONArray): JSONArray {
        fun entries(array: JSONArray) = List(array.length()) { array.getString(it) }

        val old = entries(before)
        val new = entries(sent)
        val server = entries(there)
        val kept = old.filter { it in new || it in server }
        return JSONArray(kept + new.filter { it !in old && it in server })
    }

    // The whole of [ours], either as it is or as something that was only added to.
    private fun hasText(server: String, before: String, ours: String) =
        server == ours || (ours.contains(before) && server.contains(ours))

    // [isUnsure] when what [before] holds may not be what the two started from, so that two additions are never joined.
    private fun merge(notes: Bucket<Note>, note: Note, before: Ghost, onto: Ghost, isUnsure: Boolean): Merged {
        val (properties, isClash) = NoteWriteQueue.merged(notes.schema as Note.Schema, note, before, onto)
        val isApart = isUnsure && note.content != before.content && onto.content != before.content &&
            note.content != onto.content
        if (isApart) properties.put(Note.CONTENT_PROPERTY, onto.content)

        val copy = if ((isClash || isApart) && note.content.isNotBlank()) {
            Copy(copyKey(note.simperiumKey, before, note), note, note.content)
        } else {
            null
        }

        return Merged(note.copyOnto(onto, properties), copy)
    }

    // The same for the same clash.
    private fun copyKey(key: String, before: Ghost, note: Note): String =
        UUID.nameUUIDFromBytes("$key/${before.content}/${note.content}".toByteArray()).toString().replace("-", "")

    // Returns the key of the new note. Null if an earlier try has made it.
    private fun save(notes: Bucket<Note>, copy: Copy): String? {
        if (hasRow(notes, copy.key)) return null

        // Not with Bucket.newObject, which writes through the guarded store.
        val note = notes.schema.buildWithDefaults(copy.key, JSONObject())
        note.bucket = notes
        ghosts.saveGhost(notes, Ghost(copy.key))
        save(notes, notes.newNoteLike(copy.like, copy.content, note))
        // Simperium's insert only logs a failure, such as no room, and the commit must not go on without the copy.
        if (!hasRow(notes, copy.key)) throw SQLiteFullException("No room for a copy")
        return copy.key
    }

    private fun hasRow(notes: Bucket<Note>, key: String): Boolean {
        val query = "SELECT 1 FROM objects WHERE bucket = ? AND key = ?"
        return database.rawQuery(query, arrayOf(notes.name, key)).use { it.moveToFirst() }
    }

    private fun save(notes: Bucket<Note>, note: Note) =
        rows.save(note, note.simperiumKey, note.diffableValue.toString(), notes.schema.indexesFor(note))

    private fun syncedCopy(notes: Bucket<Note>, key: String): Ghost? = try {
        ghosts.getGhost(notes, key)
    } catch (_: GhostMissingException) {
        null
    }

    private fun isSame(one: Ghost?, other: Ghost?) =
        one?.version == other?.version && one?.diffableValue?.toString() == other?.diffableValue?.toString()

    // Null also for a row too long to read, which is replaced as Simperium would.
    private fun rowData(notes: Bucket<Note>, key: String): String? = nullIfTooLong {
        val query = "SELECT data FROM objects WHERE bucket = ? AND key = ?"
        database.rawQuery(query, arrayOf(notes.name, key)).use { if (it.moveToFirst()) it.getString(0) else null }
    }

    private fun build(notes: Bucket<Note>, key: String, data: String): Note =
        notes.schema.buildWithDefaults(key, JSONObject(data)).also { it.bucket = notes }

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

    // Simperium's indexing can have left a level of its own open.
    private fun endTransactions() {
        while (database.inTransaction()) database.endTransaction()
    }

    companion object {
        /** The mark of a row with an edit that isn't queued yet, which a process that dies now would leave. */
        fun unsent(bucketName: String) = "$bucketName/unsent"
    }
}
