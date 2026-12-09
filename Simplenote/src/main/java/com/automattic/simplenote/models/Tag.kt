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
        // Get all notes with old tag to update.
        findNotes(notesBucket, tagOld).use { notes ->
            while (notes.moveToNext()) {
                val note = notes.getObject()
                val tagsNew = ArrayList<String>()
                val tagsHash = ArrayList<String>()

                // Create lists of note's tags excluding old tag.
                for (tag in note.tags) {
                    if (tag != tagOld) {
                        tagsNew.add(tag)
                        tagsHash.add(TagUtils.hashTag(tag))
                    }
                }

                // Add lexical tag to note. Update this tag's name and save it.
                if (isOldIdEqualToNewHash) {
                    tagsNew.add(tagNew)

                    if (name != tagNew) {
                        name = tagNew
                        save()
                    }
                    // Add new canonical tag to note and create new tag. Delete this tag.
                } else {
                    // Add new tag if note doesn't already have same hashed tag.
                    if (!tagsHash.contains(TagUtils.hashTag(tagNew))) {
                        tagsNew.add(TagUtils.getCanonicalFromLexical(tagsBucket, tagNew) ?: tagNew)
                    }

                    // Create new tag if canonical tag doesn't already exist.
                    if (!TagUtils.hasCanonicalOfLexical(tagsBucket, tagNew)) {
                        TagUtils.createTag(tagsBucket, tagNew, index)
                    }

                    delete()
                }

                // Add new tags to note and save it.
                note.tags = tagsNew
                note.save()
            }
        }
    }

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
