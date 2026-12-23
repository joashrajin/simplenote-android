package com.automattic.simplenote.repositories

import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface TagsRepository {
    fun saveTag(tagName: String): Boolean
    suspend fun saveTagAsync(tagName: String): Boolean
    fun isTagValid(tagName: String): Boolean
    suspend fun isTagMissing(tagName: String): Boolean
    suspend fun isTagConflict(tagName: String, oldTagName: String): Boolean
    suspend fun getCanonicalTagName(tagName: String): String

    /** Saves every note that has [oldTag], so it can take seconds. Returns false if [tagName] can't be a tag. */
    suspend fun renameTag(tagName: String, oldTag: Tag): Boolean

    /** The hash of the name that the tag [key] now goes by, if it was renamed or merged away on this device. */
    fun renamedTo(key: String): String? = null

    /**
     * The keys of tags that are being renamed or deleted, and of the tags their notes are given. Meanwhile the old tag
     * is still listed although its notes have moved on, and the new one can be listed without a note count.
     */
    fun tagsBeingChanged(): Flow<Set<String>> = flowOf(emptySet())
    suspend fun allTags(sortAlphabetically: Boolean = false): List<TagItem>
    suspend fun searchTags(query: String, sortAlphabetically: Boolean = false): List<TagItem>

    /**
     * Emits an initial navigation-drawer snapshot in manual or alphabetical order, followed by
     * refreshed snapshots when the underlying tags change.
     */
    fun navigationTags(sortAlphabetically: Boolean): Flow<List<Tag>>

    /**
     * Tag names for the search-suggestion overlay, exactly as NoteListFragment.getTagSuggestions
     * queried them: every tag ordered by note count (most used first); a query ending in the
     * literal tag: prefix suppresses the name filter, any other query is matched with a
     * contains-LIKE on the raw text. Not [searchTags] — that orders byKey and pays for note
     * counts the overlay never shows.
     */
    suspend fun suggestTags(query: String): List<String>
    suspend fun deleteTag(tag: Tag)

    /** Whether [deleteTag] would take the tag off any note. A listed note count can be older than the notes. */
    suspend fun isTagOnNotes(tag: Tag): Boolean
    suspend fun tagsChanged(): Flow<Boolean>
}
