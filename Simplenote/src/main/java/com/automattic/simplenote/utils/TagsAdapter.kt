package com.automattic.simplenote.utils

import android.content.Context
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import com.automattic.simplenote.R
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.search.NoteFilter

class TagsAdapter private constructor(
    private val mContext: Context,
    initialTags: List<Tag>?,
    private val renamedTo: (String) -> String?
) : BaseAdapter() {

    constructor(context: Context, renamedTo: (String) -> String? = { null }) : this(context, null, renamedTo)

    private var tags: List<Tag>? = null
    private val mAllNotesItem: TagMenuItem
    private val mTrashItem: TagMenuItem
    private val mUntaggedNotesItem: TagMenuItem

    init {
        mAllNotesItem = TagMenuItem(ALL_NOTES_ID, R.string.all_notes, NoteFilter.AllNotes)
        mTrashItem = TagMenuItem(TRASH_ID, R.string.trash, NoteFilter.Trash)
        mUntaggedNotesItem = TagMenuItem(UNTAGGED_NOTES_ID, R.string.untagged_notes, NoteFilter.Untagged)
        submitList(initialTags)
    }

    fun submitList(tags: List<Tag>?) {
        this.tags = tags
        notifyDataSetChanged()
    }

    override fun getCount(): Int {
        return mMinimumItemsPrimary + mMinimumItemsSecondary + getCountCustom()
    }

    fun getCountCustom(): Int {
        return tags?.size ?: 0
    }

    fun getDefaultItem(): TagMenuItem {
        return getItem(DEFAULT_ITEM_POSITION)
    }

    fun getTrashItem(): TagMenuItem {
        return mTrashItem
    }

    override fun getItem(i: Int): TagMenuItem {
        if (i == 0) {
            return mAllNotesItem
        } else if (i == 1) {
            return mTrashItem
        } else if (i == getCount() - 1) {
            return mUntaggedNotesItem
        } else {
            return TagMenuItem(i, tags!![i - mMinimumItemsPrimary])
        }
    }

    override fun getItemId(position: Int): Long {
        return getItem(position).id
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View? {
        return null
    }

    fun getPosition(mSelectedTag: TagMenuItem): Int {
        if (mSelectedTag.id == ALL_NOTES_ID.toLong()) return 0
        if (mSelectedTag.id == TRASH_ID.toLong()) return 1
        if (mSelectedTag.id == UNTAGGED_NOTES_ID.toLong()) {
            return if (getCountCustom() == 0) -1 else getCount() - 1
        }
        val tags = tags ?: return -1
        for (i in tags.indices) {
            if (tags[i].getSimperiumKey() == mSelectedTag.key) {
                return i + mMinimumItemsPrimary
            }
        }
        return -1
    }

    fun rebindSelection(selectedTag: TagMenuItem?): SelectionUpdate {
        if (selectedTag == null) {
            return SelectionUpdate(getDefaultItem(), true, false)
        }
        var position = getPosition(selectedTag)
        if (position == -1) {
            position = getPositionAfterRename(selectedTag.key)
        }
        if (position == -1) {
            return SelectionUpdate(getDefaultItem(), true, false)
        }
        val reboundTag = getItem(position)
        val isRenamed = selectedTag.key != null && selectedTag.name != reboundTag.name
        return SelectionUpdate(reboundTag, false, isRenamed)
    }

    // A renamed or merged tag is found by the hash of its new name, which is its key unless the two have drifted apart.
    private fun getPositionAfterRename(key: String?): Int {
        val hash = key?.let(renamedTo) ?: return -1
        val index = tags?.indexOfFirst { it.simperiumKey == hash || TagUtils.hashTag(it.name) == hash } ?: -1
        return if (index == -1) -1 else index + mMinimumItemsPrimary
    }

    fun getTagFromItem(item: MenuItem): TagMenuItem {
        return when (item.itemId) {
            ALL_NOTES_ID -> mAllNotesItem
            TRASH_ID -> mTrashItem
            UNTAGGED_NOTES_ID -> mUntaggedNotesItem
            else -> getItem(item.itemId)
        }
    }

    inner class TagMenuItem internal constructor(
        @JvmField val id: Long,
        @JvmField val key: String?,
        @JvmField val name: String,
        private val filter: NoteFilter
    ) {
        fun getFilter(): NoteFilter = filter

        internal constructor(id: Int, tag: Tag) : this(
            id.toLong(),
            tag.getSimperiumKey(),
            tag.name,
            NoteFilter.InTag(tag.name)
        )

        internal constructor(id: Int, resourceId: Int, filter: NoteFilter) : this(
            id.toLong(),
            null,
            mContext.getResources().getString(resourceId),
            filter
        )
    }

    inner class SelectionUpdate internal constructor(
        @JvmField val item: TagMenuItem,
        @JvmField val isMissing: Boolean,
        @JvmField val isRenamed: Boolean
    ) {
        fun getFilterRefresh(isInitial: Boolean): FilterRefresh {
            if (isInitial) {
                return FilterRefresh.INITIAL
            }
            if (isMissing || isRenamed) {
                return FilterRefresh.AUTOMATIC
            }
            return FilterRefresh.NONE
        }
    }

    enum class FilterRefresh {
        NONE,
        INITIAL,
        AUTOMATIC
    }

    companion object {
        const val DEFAULT_ITEM_POSITION = 0
        const val ALL_NOTES_ID = -1
        const val TRASH_ID = -2
        const val SETTINGS_ID = -3
        const val TAGS_ID = -4
        const val UNTAGGED_NOTES_ID = -5
        private val mMinimumItemsPrimary = intArrayOf(R.string.all_notes, R.string.trash).size
        private val mMinimumItemsSecondary = intArrayOf(R.string.untagged_notes).size
    }
}
