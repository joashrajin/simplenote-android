package com.automattic.simplenote

/**
 * The most keys that have the same order in [old] as in [new], which a comparison of the two lists can leave where
 * they are. Every other key was removed, added or moved. Keys don't repeat.
 */
internal fun keptInOrder(old: List<String>, new: List<String>): Set<String> {
    val oldPositions = HashMap<String, Int>(old.size * 2)
    old.forEachIndexed { position, key -> oldPositions[key] = position }
    // The longest run of rising old positions in the new list, by patience sorting. ends[n] is where in the new list
    // the run of n + 1 with the lowest last position ends, and before links each row to the one before it in its run.
    val positions = IntArray(new.size) { oldPositions[new[it]] ?: -1 }
    val ends = IntArray(new.size)
    val before = IntArray(new.size)
    var length = 0
    for (index in new.indices) {
        val position = positions[index]
        if (position < 0) {
            continue
        }
        var low = 0
        var high = length
        while (low < high) {
            val middle = (low + high) / 2
            if (positions[ends[middle]] < position) low = middle + 1 else high = middle
        }
        before[index] = if (low > 0) ends[low - 1] else -1
        ends[low] = index
        length = maxOf(length, low + 1)
    }
    val kept = HashSet<String>(length * 2)
    var index = if (length > 0) ends[length - 1] else -1
    while (index >= 0) {
        kept.add(new[index])
        index = before[index]
    }
    return kept
}
