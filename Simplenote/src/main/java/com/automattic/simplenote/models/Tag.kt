package com.automattic.simplenote.models

import com.automattic.simplenote.models.Note.Companion.TAGS_PROPERTY
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.Bucket.ObjectCursor
import com.simperium.client.BucketObject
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

    @Throws(BucketObjectNameInvalid::class)
    fun renameTo(tagOld: String, tagNew: String, index: Int, notesBucket: Bucket<Note>) {
        // When old tag ID is equal to new tag hash, tag is being renamed to lexical variation.
        val isOldIdEqualToNewHash = simperiumKey == TagUtils.hashTag(tagNew)
        @Suppress("UNCHECKED_CAST")
        val tagsBucket = bucket as Bucket<Tag>
        val tagOldHash = TagUtils.hashTag(tagOld)
        val tagNewHash = TagUtils.hashTag(tagNew)

        // Rename or replace the tag object outside the notes loop, so it changes even when no note has the tag.
        val tagNewOnNotes = if (isOldIdEqualToNewHash) {
            // Update this tag's name and save it.
            if (name != tagNew) {
                name = tagNew
                save()
            }
            tagNew
        } else {
            // Create new tag if canonical tag doesn't already exist. This tag is deleted below.
            val canonical = TagUtils.getCanonicalFromLexical(tagsBucket, tagNew) ?: tagNew
            if (!TagUtils.hasCanonicalOfLexical(tagsBucket, tagNew)) {
                TagUtils.createTag(tagsBucket, tagNew, index)
            }
            canonical
        }

        // Get all notes with old tag to update.
        val renamedNotes = findNotes(notesBucket, tagOld).use {
            renameOnNotes(notesBucket, it, tagOldHash, tagNewHash, tagNewOnNotes)
        }

        // LIKE folds ASCII case only, so it misses notes holding a non-ASCII case or normalization variant of the
        // old tag. Scan every note before the old tag can be deleted out from under them. The scan runs on the
        // caller's thread, so skip it for ASCII names, which LIKE already matches in every case.
        if (renamedNotes == 0 && tagOld.any { it.code > ASCII_MAX }) {
            notesBucket.query().execute().use {
                renameOnNotes(notesBucket, it, tagOldHash, tagNewHash, tagNewOnNotes)
            }
        }

        if (!isOldIdEqualToNewHash) {
            delete()
        }
    }

    private fun renameOnNotes(
        notesBucket: Bucket<Note>,
        notes: ObjectCursor<Note>,
        tagOldHash: String,
        tagNewHash: String,
        tagNewOnNotes: String,
    ): Int {
        var renamed = 0
        // The cursor is only a pre-filter: skip notes that don't hold the old tag in any case.
        val taggedNotes = notes.readAll { it.hasTagWithHash(tagOldHash) }

        for (taggedNote in taggedNotes) {
            // Start from what was saved since the read, which can also have removed the tag.
            val note = notesBucket.getNewest(taggedNote)

            if (!note.hasTagWithHash(tagOldHash)) {
                continue
            }

            // Create list of note's tags excluding every case variant of old tag.
            val tagsNew = note.tags.filterTo(ArrayList<String>()) { TagUtils.hashTag(it) != tagOldHash }

            // Add new tag if note doesn't already have same hashed tag.
            if (tagsNew.none { TagUtils.hashTag(it) == tagNewHash }) {
                tagsNew.add(tagNewOnNotes)
            }

            // Add new tags to note and save it.
            note.tags = tagsNew
            note.save()
            renamed++
        }
        return renamed
    }

    private fun Note.hasTagWithHash(hash: String) = tags.any { TagUtils.hashTag(it) == hash }

    fun findNotes(notesBucket: Bucket<Note>, name: String): ObjectCursor<Note> =
        notesBucket.query().where(TAGS_PROPERTY, ComparisonType.LIKE, name).execute()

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
        const val NOTE_COUNT_INDEX_NAME = "note_count"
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
