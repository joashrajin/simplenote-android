package com.automattic.simplenote.utils

import org.json.JSONArray

/**
 * [current] with the entries that [after] added to or removed from [before], as for a note's tags and system tags.
 * Entries keep their order, added ones follow, and one that differs from an entry only as tags can isn't added again.
 */
internal fun withEntryChanges(current: JSONArray, before: JSONArray, after: JSONArray): JSONArray {
    fun entries(array: JSONArray) = List(array.length()) { array.getString(it) }

    val old = entries(before)
    val new = entries(after)
    val merged = entries(current).filterNot { it in old && it !in new }.toMutableList()
    val names = merged.mapTo(HashSet()) { TagUtils.hashTag(it) }
    new.filterNot { it in old }.forEach { if (names.add(TagUtils.hashTag(it))) merged.add(it) }
    return JSONArray(merged)
}
