package com.automattic.simplenote

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class NoteListOrderTest {
    @Test
    fun theKeptKeysAreALongestRunInTheSameOrderInBothLists() {
        val random = Random(1)
        repeat(2_000) {
            val keys = (0 until random.nextInt(30)).map { "note$it" }
            val old = keys.filter { random.nextInt(5) != 0 }.shuffledSome(random)
            val new = keys.filter { random.nextInt(5) != 0 }.shuffledSome(random)

            val kept = keptInOrder(old, new)

            assertEquals("$old $new", old.filter { it in kept }, new.filter { it in kept })
            assertEquals("$old $new", longestCommonLength(old, new), kept.size)
        }
    }

    // Some lists barely change and some are all over the place.
    private fun List<String>.shuffledSome(random: Random): List<String> {
        val list = toMutableList()
        repeat(random.nextInt(size + 1)) { list.add(random.nextInt(list.size), list.removeAt(random.nextInt(list.size))) }
        return list
    }

    private fun longestCommonLength(old: List<String>, new: List<String>): Int {
        val lengths = Array(old.size + 1) { IntArray(new.size + 1) }
        for (i in old.indices) {
            for (j in new.indices) {
                lengths[i + 1][j + 1] =
                    if (old[i] == new[j]) lengths[i][j] + 1 else maxOf(lengths[i][j + 1], lengths[i + 1][j])
            }
        }
        return lengths[old.size][new.size]
    }
}
