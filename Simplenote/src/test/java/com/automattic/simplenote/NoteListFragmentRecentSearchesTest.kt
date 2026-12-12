package com.automattic.simplenote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteListFragmentRecentSearchesTest {
    @Test
    fun blankValuesAreBlank() {
        listOf(null, "", " ", " \t\n", " ", " ", "　 ").forEach {
            assertTrue("<$it> should be blank", NoteListFragment.isBlank(it))
        }
    }

    @Test
    fun valuesWithTextAreNotBlank() {
        listOf("a", " beta ", " x", "tag:work").forEach {
            assertFalse("<$it> should not be blank", NoteListFragment.isBlank(it))
        }
    }

    @Test
    fun storedBlankRecentSearchesAreOmitted() {
        val recents = listOf("alpha", " \t", " ", " ", " beta ")

        assertEquals(listOf("alpha", " beta "), NoteListFragment.nonBlankRecentSearches(recents))
    }

    @Test
    fun addingASearchDropsStoredBlanksBeforeApplyingTheLimit() {
        val recents = listOf("one", "\t", "two", "three", "four")

        assertEquals(
            listOf("zero", "one", "two", "three", "four"),
            NoteListFragment.withRecentSearch(recents, "zero", 0)
        )
    }

    @Test
    fun addingASearchKeepsAtMostFiveEntries() {
        val recents = listOf("one", "two", "three", "four", "five")

        assertEquals(
            listOf("zero", "one", "two", "three", "four"),
            NoteListFragment.withRecentSearch(recents, "zero", 0)
        )
    }

    @Test
    fun addingAnExistingSearchMovesIt() {
        val recents = listOf("alpha", "beta", "gamma")

        assertEquals(listOf("gamma", "alpha", "beta"), NoteListFragment.withRecentSearch(recents, "gamma", 0))
    }

    @Test
    fun restoringADeletedSearchUsesTheVisibleIndex() {
        val visible = NoteListFragment.nonBlankRecentSearches(listOf("\t", "alpha", " ", "beta"))
        val removedIndex = visible.indexOf("beta")
        visible.remove("beta")

        assertEquals(1, removedIndex)
        assertEquals(listOf("alpha", "beta"), NoteListFragment.withRecentSearch(visible, "beta", removedIndex))
    }

    @Test
    fun anIndexOutsideTheListIsClamped() {
        val recents = listOf("alpha", "beta")

        assertEquals(listOf("gamma", "alpha", "beta"), NoteListFragment.withRecentSearch(recents, "gamma", -1))
        assertEquals(listOf("alpha", "beta", "gamma"), NoteListFragment.withRecentSearch(recents, "gamma", 9))
    }

    @Test
    fun theStoredListIsNotChanged() {
        val recents = mutableListOf("alpha", " ", "beta")

        NoteListFragment.withRecentSearch(recents, "gamma", 0)

        assertEquals(listOf("alpha", " ", "beta"), recents)
    }
}
