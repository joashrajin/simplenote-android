package com.automattic.simplenote.search

data class NoteSearchRequest(
    val filter: NoteFilter,
    val rawSearch: String?,
    val sort: SortOrder,
    val pinnedFirst: Boolean,
    // Whether a last "tag:" term with no space after it matches the tags it begins.
    val isLastTagPrefix: Boolean = false,
    val limit: Int? = null,
)
