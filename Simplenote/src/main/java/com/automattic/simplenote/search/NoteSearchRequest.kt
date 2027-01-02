package com.automattic.simplenote.search

enum class NoteSearchProjection {
    FULL,
    TITLE_AND_PREVIEW,
}

data class NoteSearchRequest(
    val filter: NoteFilter,
    val rawSearch: String?,
    val sort: SortOrder,
    val pinnedFirst: Boolean,
    // Whether a last "tag:" term with no space after it matches the tags it begins.
    val isLastTagPrefix: Boolean = false,
    val projection: NoteSearchProjection = NoteSearchProjection.FULL,
    val limit: Int? = null,
)
