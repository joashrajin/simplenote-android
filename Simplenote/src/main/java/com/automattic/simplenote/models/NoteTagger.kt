package com.automattic.simplenote.models

import android.util.Log
import com.automattic.simplenote.utils.TagUtils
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
                val currentTags = bucket?.let { getStoredTags(it, key) }
                if (!currentTags.isNullOrEmpty()) {
                    refreshTagObservers()
                }
            }
            Bucket.ChangeType.MODIFY -> {
                if (previousTags != null) {
                    val currentTags = bucket?.let { getStoredTags(it, key) }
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

    private fun getStoredTags(notesBucket: Bucket<Note>, key: String): Set<String>? =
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
