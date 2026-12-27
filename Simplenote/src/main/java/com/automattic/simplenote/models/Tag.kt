package com.automattic.simplenote.models

import com.automattic.simplenote.models.Note.Companion.TAGS_PROPERTY
import com.automattic.simplenote.storingAtOnce
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObject
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketObjectNameInvalid
import com.simperium.client.BucketSchema
import com.simperium.client.Query
import com.simperium.client.Query.ComparisonType
import org.json.JSONObject
import java.util.Locale

open class Tag : BucketObject {
    constructor(key: String?) : super(key, JSONObject())

    constructor(key: String?, properties: JSONObject?) : super(key, properties)

    open var name: String
        get() = (getProperty(NAME_PROPERTY) as? String) ?: simperiumKey
        set(value) {
            setProperty(NAME_PROPERTY, value)
        }

    val index: Int?
        get() = getProperty(INDEX_PROPERTY) as? Int

    fun hasIndex(): Boolean = getProperty(INDEX_PROPERTY) != null

    fun setIndex(tagIndex: Int?) {
        if (tagIndex == null) {
            properties.remove(INDEX_PROPERTY)
        } else {
            setProperty(INDEX_PROPERTY, tagIndex)
        }
    }

    /** Returns whether this tag is deleted, as another one took its place. The bucket can still be storing that. */
    @Throws(BucketObjectNameInvalid::class)
    fun renameTo(tagOld: String, tagNew: String, index: Int, notesBucket: Bucket<Note>): Boolean {
        val tagOldHash = TagUtils.hashTag(tagOld)
        val tagNewHash = TagUtils.hashTag(tagNew)
        // When old tag ID is equal to new tag hash, tag is being renamed to lexical variation.
        val isOldIdEqualToNewHash = simperiumKey == tagNewHash
        @Suppress("UNCHECKED_CAST")
        val tagsBucket = bucket as Bucket<Tag>

        // A new tag is created only once the notes are read, so that a failed read leaves nothing new behind.
        var createNewTag: (() -> Unit)? = null
        val tagNewOnNotes = if (isOldIdEqualToNewHash) {
            tagNew
        } else {
            // Resolve canonical tag once; create new tag only if it doesn't already exist.
            // This tag is deleted below after all matching notes are updated.
            val existingTag = try {
                tagsBucket.getObject(tagNewHash)
            } catch (_: BucketObjectMissingException) {
                null
            }
            if (existingTag != null) {
                existingTag.name
            } else {
                createNewTag = {
                    // Stored before the old tag is deleted below.
                    storingAtOnce { TagUtils.createTag(tagsBucket, tagNew, index) }
                    createNewTag = null
                }
                tagNew
            }
        }

        // Get all notes with old tag to update.
        val renameOnNotes = { notes: Query<Note> ->
            // The query is only a pre-filter: skip notes that don't hold the old tag in any case.
            notesBucket.changeNotes(notes, includeUnstored = true, { it.hasTagWithHash(tagOldHash) }) { note ->
                val tags = note.tags
                val tagHashes = HashSet<String>(tags.size)
                val tagsNew = ArrayList<String>(tags.size)

                // Create list of note's tags excluding every case variant of old tag.
                for (tag in tags) {
                    val hash = TagUtils.hashTag(tag)
                    if (hash != tagOldHash) {
                        tagsNew.add(tag)
                        tagHashes.add(hash)
                    }
                }

                // Add new tag if note doesn't already have same hashed tag.
                if (tagNewHash !in tagHashes) {
                    tagsNew.add(tagNewOnNotes)
                }

                // Before the first note that names it.
                createNewTag?.invoke()

                // Add new tags to note and save it.
                note.tags = tagsNew
                note.save()
            }
        }
        var isFinished = renameOnNotes(findNotes(notesBucket, tagOld))

        // LIKE folds ASCII case only, so it misses notes holding a non-ASCII case or normalization variant of the
        // old tag. Scan every note before the old tag can be deleted out from under them. The scan reads the whole
        // library, so skip it for ASCII names, which LIKE already matches in every case.
        if (isFinished && tagOld.any { it.code > ASCII_MAX }) {
            isFinished = renameOnNotes(notesBucket.query())
        }

        // The tag changes outside the notes loop, so that it does even when no note has it. A change of case renames
        // this tag last: if a note's change fails, the old name stays and saving again goes on with the rest.
        if (isFinished) {
            createNewTag?.invoke()
            if (isOldIdEqualToNewHash && name != tagNew) {
                name = tagNew
                save()
            }
        }

        val isReplaced = isFinished && !isOldIdEqualToNewHash
        if (isReplaced) {
            delete()
        }

        return isReplaced
    }

    private fun Note.hasTagWithHash(hash: String) = tags.any { TagUtils.hashTag(it) == hash }

    fun findNotes(notesBucket: Bucket<Note>, name: String): Query<Note> =
        notesBucket.query().where(TAGS_PROPERTY, ComparisonType.LIKE, name)

    class Schema : BucketSchema<Tag>() {
        init {
            autoIndex()
        }

        override fun getRemoteName(): String = BUCKET_NAME

        override fun build(key: String?, properties: JSONObject?): Tag = Tag(key, properties)

        override fun update(tag: Tag, properties: JSONObject) {
            tag.properties = properties
        }
    }

    companion object {
        private const val BUCKET_NAME = "tag"
        const val NAME_PROPERTY = "name"
        private const val INDEX_PROPERTY = "index"
        private const val ASCII_MAX = 0x7F

        @JvmStatic
        fun all(bucket: Bucket<Tag>): Query<Tag> =
            bucket.query().order(INDEX_PROPERTY).orderByKey()

        @JvmStatic
        fun allWithName(bucket: Bucket<Tag>): Query<Tag> =
            all(bucket).include(NAME_PROPERTY)

        @JvmStatic
        fun allSortedAlphabetically(bucket: Bucket<Tag>): Query<Tag> {
            val lowerCaseOrderBy = String.format(Locale.US, "LOWER(%s)", NAME_PROPERTY)
            return bucket.query().include(NAME_PROPERTY).order(lowerCaseOrderBy)
        }
    }
}
