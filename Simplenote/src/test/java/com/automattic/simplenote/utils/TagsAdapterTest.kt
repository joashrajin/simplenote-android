package com.automattic.simplenote.utils

import android.content.Context
import android.content.res.Resources
import android.view.MenuItem
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.search.NoteFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class TagsAdapterTest {
    private lateinit var adapter: TagsAdapter

    @Before
    fun setUp() {
        val resources = mock<Resources> {
            on { getString(any()) } doReturn "special"
        }
        val context = mock<Context> {
            on { this.resources } doReturn resources
        }
        adapter = TagsAdapter(context)
    }

    @Test
    fun selectedCustomTagKeepsItsPositionByKeyAfterReordering() {
        val alpha = Tag("alpha")
        val beta = Tag("beta")
        adapter.submitList(listOf(alpha, beta))
        val selectedAlpha = adapter.getItem(2)

        adapter.submitList(listOf(beta, alpha))

        val update = adapter.rebindSelection(selectedAlpha)
        assertFalse(update.isMissing)
        assertFalse(update.isRenamed)
        assertEquals(TagsAdapter.FilterRefresh.NONE, update.getFilterRefresh(false))
        assertEquals(TagsAdapter.FilterRefresh.INITIAL, update.getFilterRefresh(true))
        assertEquals(3L, update.item.id)
        assertEquals("alpha", update.item.name)
    }

    @Test
    fun selectedCustomTagUsesItsStableKeyAcrossLexicalRenames() {
        val tag = Tag("stable-key")
        tag.name = "work"
        adapter.submitList(listOf(tag))
        val selected = adapter.getItem(2)

        tag.name = "Work"
        adapter.submitList(listOf(tag))

        val update = adapter.rebindSelection(selected)
        assertFalse(update.isMissing)
        assertTrue(update.isRenamed)
        assertEquals(TagsAdapter.FilterRefresh.AUTOMATIC, update.getFilterRefresh(false))
        assertEquals(2L, update.item.id)
        assertEquals("Work", update.item.name)
    }

    @Test
    fun removedCustomTagDoesNotResolveToAnotherTagAtItsOldPosition() {
        val alpha = Tag("alpha")
        val beta = Tag("beta")
        adapter.submitList(listOf(alpha, beta))
        val selectedAlpha = adapter.getItem(2)

        adapter.submitList(listOf(beta))

        val update = adapter.rebindSelection(selectedAlpha)
        assertTrue(update.isMissing)
        assertFalse(update.isRenamed)
        assertEquals(TagsAdapter.FilterRefresh.AUTOMATIC, update.getFilterRefresh(false))
        assertEquals(TagsAdapter.ALL_NOTES_ID.toLong(), update.item.id)
    }

    @Test
    fun untaggedSelectionIsUnavailableWithoutCustomTags() {
        val untagged = adapter.getItem(adapter.count - 1)

        val update = adapter.rebindSelection(untagged)
        assertTrue(update.isMissing)
        assertEquals(TagsAdapter.FilterRefresh.AUTOMATIC, update.getFilterRefresh(false))
        assertEquals(TagsAdapter.ALL_NOTES_ID.toLong(), update.item.id)
    }

    @Test
    fun customMenuSelectionKeepsTheTagKey() {
        val tag = Tag("stable-key")
        tag.name = "work"
        adapter.submitList(listOf(tag))
        val menuItem = mock<MenuItem> {
            on { itemId } doReturn 2
        }

        val selected = adapter.getTagFromItem(menuItem)

        assertEquals("stable-key", selected.key)
        assertEquals("work", selected.name)
    }

    @Test
    fun getPositionReturnsZeroForAllNotesItem() {
        val allNotes = adapter.getItem(0)

        assertEquals(0, adapter.getPosition(allNotes))
    }

    @Test
    fun getPositionReturnsOneForTrashItem() {
        val trash = adapter.getItem(1)

        assertEquals(1, adapter.getPosition(trash))
    }

    @Test
    fun getPositionReturnsMinusOneForUntaggedWithoutCustomTags() {
        val untagged = adapter.getItem(adapter.count - 1)

        assertEquals(-1, adapter.getPosition(untagged))
    }

    @Test
    fun getPositionReturnsLastPositionForUntaggedWithCustomTags() {
        adapter.submitList(listOf(Tag("alpha")))
        val untagged = adapter.getItem(adapter.count - 1)

        assertEquals(adapter.count - 1, adapter.getPosition(untagged))
    }

    @Test
    fun getPositionFindsCustomTagsByTheirKey() {
        adapter.submitList(listOf(Tag("alpha"), Tag("beta")))

        assertEquals(2, adapter.getPosition(adapter.getItem(2)))
        assertEquals(3, adapter.getPosition(adapter.getItem(3)))
    }

    @Test
    fun getPositionReturnsMinusOneForRemovedCustomTag() {
        adapter.submitList(listOf(Tag("alpha"), Tag("beta")))
        val alpha = adapter.getItem(2)

        adapter.submitList(listOf(Tag("beta")))

        assertEquals(-1, adapter.getPosition(alpha))
    }

    @Test
    fun getPositionReturnsMinusOneWhenTagListIsNull() {
        adapter.submitList(listOf(Tag("alpha")))
        val alpha = adapter.getItem(2)

        adapter.submitList(null)

        assertEquals(-1, adapter.getPosition(alpha))
    }

    @Test
    fun getCountAndCountCustomReflectMinimumAndCustomItems() {
        assertEquals(3, adapter.count)
        assertEquals(0, adapter.getCountCustom())

        adapter.submitList(listOf(Tag("alpha"), Tag("beta")))

        assertEquals(5, adapter.count)
        assertEquals(2, adapter.getCountCustom())
    }

    @Test
    fun getDefaultItemIsTheAllNotesItem() {
        val defaultItem = adapter.getDefaultItem()

        assertEquals(TagsAdapter.ALL_NOTES_ID.toLong(), defaultItem.id)
        assertEquals(NoteFilter.AllNotes, defaultItem.getFilter())
    }

    @Test
    fun getTagFromItemResolvesSpecialIds() {
        val allNotesMenu = mock<MenuItem> {
            on { itemId } doReturn TagsAdapter.ALL_NOTES_ID
        }
        val trashMenu = mock<MenuItem> {
            on { itemId } doReturn TagsAdapter.TRASH_ID
        }
        val untaggedMenu = mock<MenuItem> {
            on { itemId } doReturn TagsAdapter.UNTAGGED_NOTES_ID
        }

        assertEquals(TagsAdapter.ALL_NOTES_ID.toLong(), adapter.getTagFromItem(allNotesMenu).id)
        assertEquals(TagsAdapter.TRASH_ID.toLong(), adapter.getTagFromItem(trashMenu).id)
        assertEquals(TagsAdapter.UNTAGGED_NOTES_ID.toLong(), adapter.getTagFromItem(untaggedMenu).id)
    }
}
