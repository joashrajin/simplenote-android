package com.automattic.simplenote.models

import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.database
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketObjectNameInvalid
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap

/**
 * Listens to the notes bucket and creates tags for any non-existent tags in the tags bucket.
 */
class NoteTagger(private val tagsBucket: Bucket<Tag>) : Bucket.Listener<Note> {
    private val tagsBeforeUpdate = ConcurrentHashMap<String, Set<String>>()

    @Volatile
    private var cachedDatabase: Pair<Bucket<Note>, SQLiteDatabase>? = null

    /*
     * When a note is saved check its array of tags to make sure there is a corresponding tag
     * object and create one if necessary. Re-save all tags so their indexes are updated.
     */
    override fun onSaveObject(bucket: Bucket<Note>?, note: Note) {
        if (note.isSaveWithNothingToSync) {
            return
        }

        for (name in note.tags) {
            try {
                TagUtils.createTagIfMissing(tagsBucket, name)
            } catch (e: BucketObjectNameInvalid) {
                Log.e("Simplenote.NoteTagger", "Invalid tag name \"$name\"", e)
            }
        }
    }

    override fun onDeleteObject(bucket: Bucket<Note>?, note: Note?) {
    }

    override fun onNetworkChange(bucket: Bucket<Note>?, changeType: Bucket.ChangeType?, key: String?) {
        if (changeType == Bucket.ChangeType.RESET) {
            tagsBeforeUpdate.clear()
            return
        }

        if (key == null) {
            return
        }

        val previousTags = tagsBeforeUpdate.remove(key)

        when (changeType) {
            Bucket.ChangeType.INSERT -> {
                if (bucket != null && orNull { hasStoredTags(bucket, key) } == true) {
                    refreshTagObservers()
                }
            }
            Bucket.ChangeType.MODIFY -> {
                if (previousTags != null) {
                    val currentTags = bucket?.let { orNull { getStoredTags(it, key) } }
                    if (currentTags != null && previousTags != currentTags) {
                        refreshTagObservers()
                    }
                }
            }
            Bucket.ChangeType.REMOVE -> refreshTagObservers()
            else -> Unit
        }
    }

    override fun onBeforeUpdateObject(bucket: Bucket<Note>?, note: Note?) {
        val key = note?.simperiumKey
        if (key != null) {
            tagsBeforeUpdate[key] = getTags(note)
        }
    }

    override fun onLocalQueueChange(bucket: Bucket<Note>?, queuedObjects: Set<String?>?) {
    }

    override fun onSyncObject(bucket: Bucket<Note>?, key: String?) {
    }

    // Simperium's own read reports a failing database as a missing note.
    private fun <R> orNull(read: () -> R): R? = try {
        read()
    } catch (_: SQLException) {
        null
    }

    private fun hasStoredTags(notesBucket: Bucket<Note>, key: String): Boolean {
        val database = databaseOf(notesBucket)
            ?: return !getStoredTagsFromBucket(notesBucket, key).isNullOrEmpty()
        return database.rawQuery(
            "SELECT 1 FROM indexes WHERE bucket = ? AND key = ? AND name = ? " +
                "AND value IS NOT NULL AND value != '' LIMIT 1",
            arrayOf(Note.BUCKET_NAME, key, Note.TAGS_PROPERTY),
        ).use { it.moveToFirst() }
    }

    private fun getStoredTags(notesBucket: Bucket<Note>, key: String): Set<String>? {
        val database = databaseOf(notesBucket) ?: return getStoredTagsFromBucket(notesBucket, key)
        val tags = HashSet<String>()
        database.rawQuery(
            "SELECT value FROM indexes WHERE bucket = ? AND key = ? AND name = ? " +
                "AND value IS NOT NULL AND value != ''",
            arrayOf(Note.BUCKET_NAME, key, Note.TAGS_PROPERTY),
        ).use { rows ->
            while (rows.moveToNext()) {
                val tag = rows.getString(0)
                if (!tag.isNullOrEmpty()) {
                    tags.add(tag)
                }
            }
        }
        if (tags.isEmpty() && !hasStoredObject(database, key)) {
            return null
        }
        return tags
    }

    private fun hasStoredObject(database: SQLiteDatabase, key: String): Boolean =
        database.rawQuery(
            "SELECT 1 FROM objects WHERE bucket = ? AND key = ? LIMIT 1",
            arrayOf(Note.BUCKET_NAME, key),
        ).use { it.moveToFirst() }

    private fun databaseOf(notesBucket: Bucket<Note>): SQLiteDatabase? {
        val cached = cachedDatabase
        if (cached != null && cached.first === notesBucket && cached.second.isOpen) {
            return cached.second
        }
        val database = notesBucket.query()?.limit(1)?.execute()?.use { it.database() }
        if (database != null && database.isOpen) {
            cachedDatabase = notesBucket to database
        }
        return database
    }

    private fun getStoredTagsFromBucket(notesBucket: Bucket<Note>, key: String): Set<String>? =
        try {
            getTags(notesBucket.getObject(key))
        } catch (_: BucketObjectMissingException) {
            null
        }

    private fun getTags(note: Note): Set<String> {
        val storedTags = note.getProperty(Note.TAGS_PROPERTY) as? JSONArray ?: return emptySet()
        val tags = HashSet<String>()
        for (index in 0 until storedTags.length()) {
            val tag = storedTags.optString(index)
            if (tag.isNotEmpty()) {
                tags.add(tag)
            }
        }
        return tags
    }

    private fun refreshTagObservers() {
        tagsBucket.notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
    }
}
