package com.automattic.simplenote.repositories

fun interface TagNoteCountReader {
    /**
     * Returns note counts keyed by exact tag name for [targetTagNames], or `null` when no direct
     * SQLite index reader is attached and the caller should fall back to scanning the notes bucket.
     */
    fun countNotesByTag(targetTagNames: Set<String>): Map<String, Int>?

    companion object {
        val NONE = TagNoteCountReader { null }
    }
}
