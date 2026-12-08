package com.automattic.simplenote.utils

import android.util.Log
import com.automattic.simplenote.models.Tag
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketObjectNameInvalid
import com.simperium.client.Query
import java.io.UnsupportedEncodingException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

object TagUtils {
    private const val MAXIMUM_LENGTH_ENCODED_HASH = 256
    private const val TAG_INDEX_PROPERTY = "index"

    /**
     * Create a tag with the @param key and @param name in the @param bucket.
     *
     * @param bucket    {@link Bucket<Tag>} in which to create the tag.
     * @param name      {@link String} to use as tag name.
     * @param index     {@link int} to use as tag index.
     */
    @JvmStatic
    @Throws(BucketObjectNameInvalid::class)
    fun createTag(bucket: Bucket<Tag>, name: String, index: Int) {
        try {
            val tag = bucket.newObject(hashTag(name))
            tag.setName(name)
            tag.setIndex(index)
            tag.save()
        } catch (e: BucketObjectNameInvalid) {
            Log.e("createTag", "Could not create tag \"$name\"", e)
            throw BucketObjectNameInvalid(name)
        }
    }

    /**
     * Create a tag the @param key and @param name in the @param bucket if it does not exist.
     *
     * @param bucket    {@link Bucket<Tag>} in which to create the tag.
     * @param name      {@link String} to use creating the tag.
     */
    @JvmStatic
    @Throws(BucketObjectNameInvalid::class)
    fun createTagIfMissing(bucket: Bucket<Tag>, name: String) {
        if (isTagMissing(bucket, name)) {
            createTag(bucket, name, getNextTagIndex(bucket))
        }
    }

    private fun getNextTagIndex(bucket: Bucket<Tag>): Int {
        val tagCount = bucket.count()
        val highestIndexQuery = bucket.query()
            .order(TAG_INDEX_PROPERTY, Query.SortType.DESCENDING)
            .limit(1)

        return highestIndexQuery.execute().use { cursor ->
            if (!cursor.moveToNext()) {
                tagCount
            } else {
                val highestIndex = cursor.getObject().index
                if (highestIndex == null) tagCount else maxOf(tagCount, highestIndex + 1)
            }
        }
    }

    /**
     * Find the tags that match the canonical representation of tagSearch
     *
     * @param tags      {@link List<String>} list of tags where tagSearch is going to be matched.
     * @param tagSearch {@link String} tag to be searched.
     * @return          {@link List<String>} Sublist of tags that matched tagSearch's canonical
     *                  representation.
     */
    @JvmStatic
    fun findTagsMatch(tags: List<String>, tagSearch: String): List<String> {
        val tagSearchHash = hashTag(tagSearch)
        return tags.filter { hashTag(it) == tagSearchHash }
    }

    /**
     * Get the canonical representation of a tag from the hashed value of the lexical variation.
     *
     * @param bucket    {@link Bucket<Tag>} in which to get tag.
     * @param lexical   {@link String} lexical variation of tag.
     *
     * @return          {@link String} canonical of tag if exists; lexical variation otherwise.
     */
    @JvmStatic
    fun getCanonicalFromLexical(bucket: Bucket<Tag>, lexical: String): String? {
        val hashed = hashTag(lexical)

        return try {
            val tag = bucket.getObject(hashed)
            Log.d("getCanonicalFromLexical", "Tag \"$hashed\" does exist")
            tag.name
        } catch (e: BucketObjectMissingException) {
            Log.d("getCanonicalFromLexical", "Tag \"$hashed\" does not exist")
            lexical
        }
    }

    /**
     * A canonical representation of a tag exists from the hashed value of the lexical variation.
     *
     * @param bucket    {@link Bucket<Tag>} in which to get tag.
     * @param lexical   {@link String} lexical variation of tag.
     *
     * @return          {@link Boolean} TRUE if canonical tag exists; FALSE otherwise.
     */
    @JvmStatic
    fun hasCanonicalOfLexical(bucket: Bucket<Tag>, lexical: String): Boolean {
        val hashed = hashTag(lexical)

        return try {
            bucket.getObject(hashed)
            Log.d("hasCanonicalOfLexical", "Tag \"$hashed\" does exist")
            true
        } catch (e: BucketObjectMissingException) {
            Log.d("hasCanonicalOfLexical", "Tag \"$hashed\" does not exist")
            false
        }
    }

    /**
     * Hash the tag @param name with normalizing, lowercasing, and encoding.
     *
     * @param name      {@link String} to hash as the tag kay.
     *
     * @return          {@link String} hashed to use as tag key.
     */
    @JvmStatic
    fun hashTag(name: String): String {
        return try {
            val normalized = Normalizer.normalize(name, Normalizer.Form.NFC)
            val lowercased = normalized.lowercase(Locale.US)
            val encoded = URLEncoder.encode(lowercased, StandardCharsets.UTF_8.name())
            replaceEncoded(encoded)
        } catch (e: UnsupportedEncodingException) {
            // TODO: Handle encoding exception with a custom UTF-8 encoder.
            name
        }
    }

    /**
     * Determine if the hashed tag @param name is valid after normalizing, lowercasing, and encoding.
     *
     * @param name      {@link String} to hash as the tag kay.
     *
     * @return          {@link boolean} true if hashed value is valid; false otherwise.
     */
    @JvmStatic
    fun hashTagValid(name: String): Boolean {
        return try {
            val normalized = Normalizer.normalize(name, Normalizer.Form.NFC)
            val lowercased = normalized.lowercase(Locale.US)
            val encoded = replaceEncoded(URLEncoder.encode(lowercased, StandardCharsets.UTF_8.name()))
            encoded.length <= MAXIMUM_LENGTH_ENCODED_HASH
        } catch (e: UnsupportedEncodingException) {
            // TODO: Handle encoding exception with a custom UTF-8 encoder.
            false
        }
    }

    /**
     * Determine if the tag with @param name is missing from @param bucket or not.
     *
     * @param bucket    {@link Bucket<Tag>} in which to create the tag.
     * @param name      {@link String} to use creating the tag.
     *
     * @return          {@link Boolean} true if tag is missing; false otherwise.
     */
    @JvmStatic
    fun isTagMissing(bucket: Bucket<Tag>, name: String): Boolean {
        return try {
            bucket.getObject(hashTag(name))
            Log.d("isTagMissing", "Tag \"$name\" already exists")
            false
        } catch (e: BucketObjectMissingException) {
            Log.d("isTagMissing", "Tag \"$name\" does not exist")
            true
        }
    }

    /**
     * Replace certain characters in @param encoded that were not encoded with encoded value.
     *
     * All "+" characters in a tag are encoded upstream and passed as "%2B" in {@param encoded}.
     * All " " characters in a tag are encoded upstream and passed as "+" in {@param encoded}.
     * Thus, all "+" in {@param encoded} should be replaced with "%20" as an encoded space.
     *
     * @param encoded   {@link String} to replace certain characters with encoded value.
     *
     * @return          {@link String} replaced characters with encoded values.
     */
    private fun replaceEncoded(encoded: String): String {
        return encoded
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("-", "%2D")
            .replace(".", "%2E")
            .replace("_", "%5F")
    }
}
