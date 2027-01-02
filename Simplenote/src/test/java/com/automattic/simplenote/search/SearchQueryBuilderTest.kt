package com.automattic.simplenote.search

import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.SearchTokenizer
import com.simperium.client.Bucket
import com.simperium.client.Query
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Pins the exact note-list and search query shapes produced by SearchQueryBuilder. */
class SearchQueryBuilderTest {

    private lateinit var bucket: Bucket<Note>
    private val builder = SearchQueryBuilder()

    @Before
    fun setUp() {
        bucket = mock()
        whenever(bucket.query()).thenAnswer { Query<Note>(bucket) }
    }

    private fun build(
        filter: NoteFilter = NoteFilter.AllNotes,
        rawSearch: String? = null,
        sort: SortOrder = SortOrder.MODIFIED_DESC,
        pinnedFirst: Boolean = true,
        projection: NoteSearchProjection = NoteSearchProjection.FULL,
    ): Query<Note> = builder.build(
        bucket,
        NoteSearchRequest(filter, rawSearch, sort, pinnedFirst, projection = projection),
    )

    private fun conditionsOf(query: Query<Note>): List<String> = query.conditions.map { condition ->
        "${condition.key} ${condition.comparisonType.name} ${condition.subject}"
    }

    private fun includesOf(query: Query<Note>): List<String> = query.fields.map { field ->
        when (field) {
            is Query.FullTextOffsets -> "offsets:${field.name}"
            is Query.FullTextSnippet -> "snippet:${field.name}<-${field.columnName}"
            else -> field.name
        }
    }

    private fun sortersOf(query: Query<Note>): List<String> =
        query.sorters.map { sorter -> "${sorter.key} ${sorter.type.name}" }

    private fun fullTextMatch(remaining: String) =
        "null MATCH ${SearchTokenizer(remaining)}"

    private val expectedMetadataIncludes = listOf(
        "title",
        "contentPreview",
        "pinned",
        "modified",
        "created",
        "deleted",
        "hasCollaborators",
        "published",
        "markdown",
        "preview",
    )

    // openTextSearch answers such a request without building its query.
    @Test
    fun aRequestWithoutTextNeverHasWords() {
        val filters = listOf(NoteFilter.AllNotes, NoteFilter.Trash, NoteFilter.Untagged, NoteFilter.InTag("work"))

        for (filter in filters) {
            for (rawSearch in listOf(null, "", " ", " \t\n", "\u3000")) {
                for (isLastTagPrefix in listOf(false, true)) {
                    val request = NoteSearchRequest(filter, rawSearch, SortOrder.MODIFIED_DESC, true, isLastTagPrefix)

                    for (query in listOf(builder.build(bucket, request), builder.buildOrder(bucket, request))) {
                        val types = query.conditions.map { it.comparisonType }

                        assertFalse("$request", Query.ComparisonType.MATCH in types)
                    }
                }
            }
        }
    }

    // Filter shapes, as built by TagsAdapter.TagMenuItem.query() via the Note query helpers.

    @Test
    fun allNotesListShape() {
        val query = build(filter = NoteFilter.AllNotes)

        assertEquals(listOf("deleted NOT_EQUAL_TO true"), conditionsOf(query))
        assertEquals(expectedMetadataIncludes, includesOf(query))
        assertEquals(listOf("pinned DESCENDING", "modified DESCENDING"), sortersOf(query))
    }

    @Test
    fun trashListShape() {
        val query = build(filter = NoteFilter.Trash)

        assertEquals(listOf("deleted EQUAL_TO true"), conditionsOf(query))
        assertEquals(expectedMetadataIncludes, includesOf(query))
        assertEquals(listOf("pinned DESCENDING", "modified DESCENDING"), sortersOf(query))
    }

    @Test
    fun untaggedListShape() {
        val query = build(filter = NoteFilter.Untagged)

        assertEquals(listOf("deleted NOT_EQUAL_TO true", "tags EQUAL_TO null"), conditionsOf(query))
        assertEquals(expectedMetadataIncludes, includesOf(query))
        assertEquals(listOf("pinned DESCENDING", "modified DESCENDING"), sortersOf(query))
    }

    @Test
    fun inTagListShape() {
        val query = build(filter = NoteFilter.InTag("work"))

        assertEquals(listOf("deleted NOT_EQUAL_TO true", "tags EQUAL_TO work"), conditionsOf(query))
        assertEquals(expectedMetadataIncludes, includesOf(query))
        assertEquals(listOf("pinned DESCENDING", "modified DESCENDING"), sortersOf(query))
    }

    // Active search (queryNotesForSearch): all-notes shape, full text block, no pinned ordering.

    @Test
    fun activeSearchShape() {
        val query = build(rawSearch = "hello world", pinnedFirst = false)

        assertEquals(listOf("deleted NOT_EQUAL_TO true", "null MATCH hello* world*"), conditionsOf(query))
        assertEquals(
            listOf(
                "offsets:match_offsets",
                "snippet:matchedTitle<-title",
                "snippet:matchedContent<-content",
            ) + expectedMetadataIncludes,
            includesOf(query)
        )
        assertEquals(listOf("modified DESCENDING"), sortersOf(query))
    }

    @Test
    fun fullTextMatchUsesNullKeyAndMatchComparison() {
        val match = build(rawSearch = "hello", pinnedFirst = false).conditions.last()

        assertNull(match.key)
        assertEquals(Query.ComparisonType.MATCH, match.comparisonType)
        assertEquals("hello*", match.subject.toString())
    }

    // Search inside a filter (queryNotes with a search string): keeps the filter, pinned include, and ordering.

    @Test
    fun searchWithinTagKeepsFilterAndPinnedOrdering() {
        val query = build(filter = NoteFilter.InTag("work"), rawSearch = "hello")

        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "tags EQUAL_TO work", "null MATCH hello*"),
            conditionsOf(query)
        )
        assertEquals(
            listOf(
                "offsets:match_offsets",
                "snippet:matchedTitle<-title",
                "snippet:matchedContent<-content",
            ) + expectedMetadataIncludes,
            includesOf(query)
        )
        assertEquals(listOf("pinned DESCENDING", "modified DESCENDING"), sortersOf(query))
    }

    @Test
    fun searchWithinTrashKeepsDeletedCondition() {
        val query = build(filter = NoteFilter.Trash, rawSearch = "hello")

        assertEquals(listOf("deleted EQUAL_TO true", "null MATCH hello*"), conditionsOf(query))
    }

    @Test
    fun nullSearchOmitsFullTextBlock() {
        val query = build(rawSearch = null)

        assertEquals(listOf("deleted NOT_EQUAL_TO true"), conditionsOf(query))
        assertEquals(expectedMetadataIncludes, includesOf(query))
    }

    @Test
    fun emptySearchOmitsFullTextBlock() {
        val query = build(rawSearch = "")

        assertEquals(listOf("deleted NOT_EQUAL_TO true"), conditionsOf(query))
        assertEquals(expectedMetadataIncludes, includesOf(query))
    }

    @Test
    fun whitespaceSearchOmitsFullTextMatch() {
        val query = build(rawSearch = "   ")

        assertEquals(listOf("deleted NOT_EQUAL_TO true"), conditionsOf(query))
        assertEquals(expectedMetadataIncludes, includesOf(query))
    }

    // tag: extraction, as NoteListFragment.queryTags performs it.

    @Test
    fun anEmptyTagTermIsSkipped() {
        val query = build(rawSearch = "note tag:", pinnedFirst = false)

        assertEquals(listOf("deleted NOT_EQUAL_TO true", fullTextMatch("note ")), conditionsOf(query))
    }

    @Test
    fun aPrefixedLastTagMatchesTheTagsItBegins() {
        val request = NoteSearchRequest(
            NoteFilter.AllNotes, "tag:a tag:wo", SortOrder.MODIFIED_DESC, false, isLastTagPrefix = true,
        )

        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "tags LIKE a", "tags LIKE wo%"),
            conditionsOf(builder.build(bucket, request)),
        )
    }

    @Test
    fun aTagFollowedByASpaceIsMatchedWhole() {
        val request = NoteSearchRequest(
            NoteFilter.AllNotes, "tag:wo ", SortOrder.MODIFIED_DESC, false, isLastTagPrefix = true,
        )

        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "tags LIKE wo"),
            conditionsOf(builder.build(bucket, request)),
        )
    }

    @Test
    fun multipleTagTermsAndTogether() {
        val query = build(rawSearch = "tag:a tag:b note", pinnedFirst = false)

        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "tags LIKE a", "tags LIKE b", "null MATCH note*"),
            conditionsOf(query)
        )
    }

    @Test
    fun tagTermMixedWithFreeTextSearchesRemainder() {
        val query = build(rawSearch = "meeting tag:work notes", pinnedFirst = false)

        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "tags LIKE work", "null MATCH meeting* notes*"),
            conditionsOf(query)
        )
    }

    @Test
    fun bareTagPrefixAddsNoConditionAndNoFullTextMatch() {
        val query = build(rawSearch = "tag:", pinnedFirst = false)

        assertEquals(listOf("deleted NOT_EQUAL_TO true"), conditionsOf(query))
        assertEquals(expectedMetadataIncludes, includesOf(query))
    }

    @Test
    fun tagOnlySearchOmitsFullTextMatch() {
        val query = build(rawSearch = "tag:work", pinnedFirst = false)

        assertEquals(listOf("deleted NOT_EQUAL_TO true", "tags LIKE work"), conditionsOf(query))
        assertEquals(expectedMetadataIncludes, includesOf(query))
    }

    @Test
    fun tagOnlySearchWithTrailingWhitespaceOmitsFullTextMatch() {
        val query = build(rawSearch = "tag:work  ", pinnedFirst = false)

        assertEquals(listOf("deleted NOT_EQUAL_TO true", "tags LIKE work"), conditionsOf(query))
        assertEquals(expectedMetadataIncludes, includesOf(query))
    }

    @Test
    fun tagLikeValueHasNoWildcards() {
        val query = build(rawSearch = "tag:work", pinnedFirst = false)

        val subject = query.conditions.last().subject as String
        assertEquals("work", subject)
        assertFalse(subject.contains("%"))
    }

    @Test
    fun tagPrefixIsCaseSensitive() {
        val query = build(rawSearch = "TAG:work", pinnedFirst = false)

        assertEquals(listOf("deleted NOT_EQUAL_TO true", fullTextMatch("TAG:work")), conditionsOf(query))
    }

    // Sort clauses for each preference sort order.

    private val expectedSorters = mapOf(
        SortOrder.MODIFIED_DESC to "modified DESCENDING",
        SortOrder.MODIFIED_ASC to "modified ASCENDING",
        SortOrder.CREATED_DESC to "created DESCENDING",
        SortOrder.CREATED_ASC to "created ASCENDING",
        SortOrder.CONTENT_ASC to "content ASCENDING",
        SortOrder.CONTENT_DESC to "content DESCENDING",
    )

    @Test
    fun sorterForEachSortOrder() {
        for (sort in SortOrder.values()) {
            val query = build(sort = sort, pinnedFirst = false)

            assertEquals(sort.name, listOf(expectedSorters.getValue(sort)), sortersOf(query))
        }
    }

    @Test
    fun pinnedOrderingPrecedesEverySortOrder() {
        for (sort in SortOrder.values()) {
            val query = build(sort = sort, pinnedFirst = true)

            assertEquals(sort.name, listOf("pinned DESCENDING", expectedSorters.getValue(sort)), sortersOf(query))
        }
    }

    @Test
    fun parseSeparatesTagOperatorsFromFreeText() {
        assertEquals(
            ParsedSearchQuery(tags = listOf("work"), freeText = "Q4 roadmap"),
            SearchQueryBuilder.parse("tag:work Q4 roadmap"),
        )
        assertEquals(
            ParsedSearchQuery(tags = listOf("work"), freeText = "meeting notes"),
            SearchQueryBuilder.parse("meeting tag:work notes"),
        )
        assertEquals(
            ParsedSearchQuery(tags = listOf("a", "b"), freeText = "note"),
            SearchQueryBuilder.parse("tag:a tag:b note"),
        )
    }

    @Test
    fun parseTagOnlyQueryLeavesEmptyFreeText() {
        assertEquals(
            ParsedSearchQuery(tags = listOf("work"), freeText = ""),
            SearchQueryBuilder.parse("tag:work"),
        )
        assertEquals(
            ParsedSearchQuery(tags = listOf("work"), freeText = ""),
            SearchQueryBuilder.parse("tag:work   "),
        )
    }

    @Test
    fun parseIgnoresBlankAndDuplicateTagsAndHandlesEmptyInput() {
        assertEquals(
            ParsedSearchQuery(tags = emptyList(), freeText = ""),
            SearchQueryBuilder.parse(null),
        )
        assertEquals(
            ParsedSearchQuery(tags = emptyList(), freeText = ""),
            SearchQueryBuilder.parse("   "),
        )
        assertEquals(
            ParsedSearchQuery(tags = emptyList(), freeText = ""),
            SearchQueryBuilder.parse("tag:"),
        )
        assertEquals(
            ParsedSearchQuery(tags = listOf("work"), freeText = "plan"),
            SearchQueryBuilder.parse("tag:work tag:WORK plan"),
        )
    }

    @Test
    fun positiveLimitIsAppliedToQueryAndNullOrNonPositiveIsOmitted() {
        val bounded = builder.build(
            bucket,
            NoteSearchRequest(NoteFilter.AllNotes, null, SortOrder.MODIFIED_DESC, true, limit = 100),
        )
        val unbounded = builder.build(
            bucket,
            NoteSearchRequest(NoteFilter.AllNotes, null, SortOrder.MODIFIED_DESC, true, limit = null),
        )
        val zeroLimit = builder.build(
            bucket,
            NoteSearchRequest(NoteFilter.AllNotes, null, SortOrder.MODIFIED_DESC, true, limit = 0),
        )
        val negativeLimit = builder.build(
            bucket,
            NoteSearchRequest(NoteFilter.AllNotes, null, SortOrder.MODIFIED_DESC, true, limit = -5),
        )

        assertEquals(100, bounded.limit)
        assertEquals(-1, unbounded.limit)
        assertEquals(-1, zeroLimit.limit)
        assertEquals(-1, negativeLimit.limit)
    }

    @Test
    fun titleAndPreviewProjectionOmitsUnusedMetadataColumns() {
        val query = build(projection = NoteSearchProjection.TITLE_AND_PREVIEW)

        assertEquals(listOf("deleted NOT_EQUAL_TO true"), conditionsOf(query))
        assertEquals(listOf("title", "contentPreview"), includesOf(query))
        assertEquals(listOf("pinned DESCENDING", "modified DESCENDING"), sortersOf(query))
    }

    @Test
    fun titleAndPreviewProjectionSearchOmitsOffsetsSnippetsAndUnusedMetadata() {
        val query = build(
            rawSearch = "tag:work hello world",
            sort = SortOrder.CREATED_DESC,
            pinnedFirst = true,
            projection = NoteSearchProjection.TITLE_AND_PREVIEW,
        )

        assertEquals(
            listOf("deleted NOT_EQUAL_TO true", "tags LIKE work", "null MATCH hello* world*"),
            conditionsOf(query),
        )
        assertEquals(listOf("title", "contentPreview"), includesOf(query))
        assertEquals(listOf("pinned DESCENDING", "created DESCENDING"), sortersOf(query))
    }
}
