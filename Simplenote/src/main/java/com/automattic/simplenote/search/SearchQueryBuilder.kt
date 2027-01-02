package com.automattic.simplenote.search

import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.SearchTokenizer
import com.simperium.client.Bucket
import com.simperium.client.Query
import java.util.regex.Pattern
import javax.inject.Inject

/** Builds the production note-list and search queries executed by SimperiumNotesRepository. */
class SearchQueryBuilder @Inject constructor() {

    fun build(bucket: Bucket<Note>, request: NoteSearchRequest): Query<Note> = build(bucket, request, hasRows = true)

    /** The same matches in the same order, with no columns. */
    fun buildOrder(bucket: Bucket<Note>, request: NoteSearchRequest): Query<Note> =
        build(bucket, request, hasRows = false)

    private fun build(bucket: Bucket<Note>, request: NoteSearchRequest, hasRows: Boolean): Query<Note> {
        val query = when (val filter = request.filter) {
            is NoteFilter.AllNotes -> Note.all(bucket)
            is NoteFilter.Trash -> Note.allDeleted(bucket)
            is NoteFilter.Untagged -> Note.allWithNoTag(bucket)
            is NoteFilter.InTag -> Note.allInTag(bucket, filter.tagName)
        }

        val searchString = extractTagConditions(query, request)
        if (!searchString.isNullOrBlank()) {
            query.where(Query.FullTextMatch(SearchTokenizer(searchString)))
            if (hasRows && request.projection == NoteSearchProjection.FULL) {
                query.include(Query.FullTextOffsets(MATCH_OFFSETS_INDEX_NAME))
                query.include(Query.FullTextSnippet(Note.MATCHED_TITLE_INDEX_NAME, Note.TITLE_INDEX_NAME))
                query.include(Query.FullTextSnippet(Note.MATCHED_CONTENT_INDEX_NAME, Note.CONTENT_PROPERTY))
            }
        }

        if (hasRows) {
            when (request.projection) {
                NoteSearchProjection.FULL -> query.include(*METADATA_COLUMNS)
                NoteSearchProjection.TITLE_AND_PREVIEW -> query.include(*PICKER_COLUMNS)
            }
        }

        if (request.pinnedFirst) {
            query.order(Note.PINNED_INDEX_NAME, Query.SortType.DESCENDING)
        }

        when (request.sort) {
            SortOrder.MODIFIED_DESC -> query.order(Note.MODIFIED_INDEX_NAME, Query.SortType.DESCENDING)
            SortOrder.MODIFIED_ASC -> query.order(Note.MODIFIED_INDEX_NAME, Query.SortType.ASCENDING)
            SortOrder.CREATED_DESC -> query.order(Note.CREATED_INDEX_NAME, Query.SortType.DESCENDING)
            SortOrder.CREATED_ASC -> query.order(Note.CREATED_INDEX_NAME, Query.SortType.ASCENDING)
            SortOrder.CONTENT_ASC -> query.order(Note.CONTENT_PROPERTY, Query.SortType.ASCENDING)
            SortOrder.CONTENT_DESC -> query.order(Note.CONTENT_PROPERTY, Query.SortType.DESCENDING)
        }

        val limit = request.limit
        if (limit != null && limit > 0) {
            query.limit(limit)
        }

        return query
    }

    private fun extractTagConditions(query: Query<Note>, request: NoteSearchRequest): String? {
        val rawSearch = request.rawSearch
        if (rawSearch.isNullOrEmpty()) {
            return rawSearch
        }
        val matcher = TAG_PATTERN.matcher(rawSearch)
        while (matcher.find()) {
            val tag = matcher.group(1).orEmpty()
            if (tag.isEmpty()) {
                continue
            }
            val isPrefix = request.isLastTagPrefix && matcher.group(2).isNullOrEmpty()
            query.where(Note.TAGS_PROPERTY, Query.ComparisonType.LIKE, if (isPrefix) "$tag%" else tag)
        }
        return matcher.replaceAll("")
    }

    companion object {
        const val TAG_PREFIX = "tag:"
        private const val MATCH_OFFSETS_INDEX_NAME = "match_offsets"
        private val TAG_PATTERN = Pattern.compile("$TAG_PREFIX(.*?)( |\$)")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val METADATA_COLUMNS = arrayOf(
            Note.TITLE_INDEX_NAME,
            Note.CONTENT_PREVIEW_INDEX_NAME,
            Note.PINNED_INDEX_NAME,
            Note.MODIFIED_INDEX_NAME,
            Note.CREATED_INDEX_NAME,
            Note.DELETED_PROPERTY,
            Note.HAS_COLLABORATORS_INDEX_NAME,
            Note.PUBLISHED_INDEX_NAME,
            Note.MARKDOWN_INDEX_NAME,
            Note.PREVIEW_INDEX_NAME,
        )
        private val PICKER_COLUMNS = arrayOf(
            Note.TITLE_INDEX_NAME,
            Note.CONTENT_PREVIEW_INDEX_NAME,
        )

        /** The name in a "tag:" term that ends the search with no space after it. */
        fun openTag(rawSearch: String?): String? =
            rawSearch?.substringAfterLast(' ')?.substringAfter(TAG_PREFIX, "")?.takeIf { it.isNotEmpty() }

        /**
         * Separates `tag:<name>` operators from free-text search terms so callers such as
         * empty-state note creation can use clean note text and apply extracted tags separately.
         */
        @JvmStatic
        fun parse(rawSearch: String?): ParsedSearchQuery {
            if (rawSearch.isNullOrBlank()) {
                return ParsedSearchQuery(emptyList(), "")
            }

            val tags = mutableListOf<String>()
            val seenLowercase = mutableSetOf<String>()
            val matcher = TAG_PATTERN.matcher(rawSearch)
            while (matcher.find()) {
                val tag = matcher.group(1).orEmpty().trim()
                if (tag.isNotEmpty() && seenLowercase.add(tag.lowercase())) {
                    tags.add(tag)
                }
            }

            val freeText = matcher.replaceAll("")
                .trim()
                .replace(WHITESPACE_REGEX, " ")
            return ParsedSearchQuery(tags, freeText)
        }
    }
}

data class ParsedSearchQuery(
    val tags: List<String>,
    val freeText: String,
)
