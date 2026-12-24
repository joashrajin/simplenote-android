package com.automattic.simplenote

import android.annotation.SuppressLint
import android.content.Context
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.style.AbsoluteSizeSpan
import android.text.style.TextAppearanceSpan
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import androidx.recyclerview.widget.AsyncDifferConfig
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.automattic.simplenote.databinding.NoteListRowBinding
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SearchSnippetFormatter
import com.automattic.simplenote.utils.StrUtils
import com.automattic.simplenote.utils.TextHighlighter
import com.automattic.simplenote.utils.ThemeUtils
import java.util.Calendar
import java.util.concurrent.Executor

data class NoteListDisplayConfig(
    val isSearching: Boolean,
    val searchSnapshot: String?,
    val isCondensed: Boolean,
    val titleFontSize: Int,
    val previewFontSize: Int,
    val sortOrder: Int,
)

data class NoteListRow(
    val item: NoteListItem,
    val displayConfig: NoteListDisplayConfig,
    val isActivated: Boolean,
    val isPendingSync: Boolean = false,
)

class NoteListAdapter @JvmOverloads constructor(
    context: Context,
    private val listener: Listener,
    private val snippetHighlighter: SearchSnippetFormatter.SpanFactory = TextHighlighter(
        context,
        R.attr.listSearchHighlightForegroundColor,
        R.attr.listSearchHighlightBackgroundColor,
    ),
) : ListAdapter<NoteListRow, NoteListAdapter.NoteViewHolder>(createDiffConfig()) {

    interface Listener {
        fun onNoteClick(item: NoteListItem, position: Int)
        fun onNoteLongClick(item: NoteListItem, position: Int): Boolean
        fun onNoteSecondaryClick(view: View, item: NoteListItem, position: Int)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NoteViewHolder {
        val binding = NoteListRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return NoteViewHolder(binding)
    }

    override fun onBindViewHolder(holder: NoteViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onBindViewHolder(holder: NoteViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_ACTIVATED }) {
            holder.bindActivated(getItem(position).isActivated)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    inner class NoteViewHolder(private val binding: NoteListRowBinding) : RecyclerView.ViewHolder(binding.root) {
        private val titleView: TextView = binding.noteTitle
        private val contentView: TextView = binding.noteContent
        private val dateView: TextView = binding.noteDate
        private val sharedView: ImageView = binding.noteShared
        private val pinnedView: ImageView = binding.notePinned
        private val publishedView: ImageView = binding.notePublished
        private val pendingSyncView: ImageView = binding.notePendingSync
        private val statusView: View = binding.noteStatus

        private var boundTitleFontSize: Int = -1
        private var boundPreviewFontSize: Int = -1

        init {
            itemView.setOnClickListener {
                val position = adapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    listener.onNoteClick(getItem(position).item, position)
                }
            }
            itemView.setOnLongClickListener {
                val position = adapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    listener.onNoteLongClick(getItem(position).item, position)
                } else {
                    false
                }
            }
            @SuppressLint("ClickableViewAccessibility")
            itemView.setOnTouchListener { view, event ->
                if (event.buttonState == MotionEvent.BUTTON_SECONDARY &&
                    event.action == MotionEvent.ACTION_DOWN
                ) {
                    val position = adapterPosition
                    if (position != RecyclerView.NO_POSITION) {
                        listener.onNoteSecondaryClick(view, getItem(position).item, position)
                        return@setOnTouchListener true
                    }
                }
                false
            }
        }

        fun bindActivated(isActivated: Boolean) {
            itemView.isActivated = isActivated
        }

        fun bind(row: NoteListRow) {
            val context = itemView.context
            val item = row.item
            val config = row.displayConfig

            if (boundTitleFontSize != config.titleFontSize ||
                boundPreviewFontSize != config.previewFontSize
            ) {
                titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, config.titleFontSize.toFloat())
                contentView.setTextSize(TypedValue.COMPLEX_UNIT_SP, config.previewFontSize.toFloat())
                dateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, config.previewFontSize.toFloat())
                boundTitleFontSize = config.titleFontSize
                boundPreviewFontSize = config.previewFontSize
            }

            itemView.isActivated = row.isActivated
            contentView.visibility = if (config.isCondensed) View.GONE else View.VISIBLE

            val isSearching = config.isSearching
            val dateMillis = if (isSearching) dateMillisForSortOrder(item, config.sortOrder) else null
            val showDate = dateMillis != null
            dateView.text = if (dateMillis != null) {
                val calendar = Calendar.getInstance().apply { timeInMillis = dateMillis }
                DateTimeUtils.getDateTextNumeric(calendar)
            } else {
                ""
            }
            dateView.visibility = if (showDate) View.VISIBLE else View.GONE

            sharedView.visibility = if (!item.hasCollaborators || isSearching) View.GONE else View.VISIBLE
            pinnedView.visibility = if (!item.isPinned || isSearching) View.GONE else View.VISIBLE
            publishedView.visibility = if (!item.isPublished || isSearching) View.GONE else View.VISIBLE
            pendingSyncView.visibility = if (!row.isPendingSync || isSearching) View.GONE else View.VISIBLE
            val hasStatus = item.isPinned || item.isPublished || item.hasCollaborators || row.isPendingSync
            val showIcons = !isSearching && hasStatus
            statusView.visibility = if (showIcons || showDate) View.VISIBLE else View.GONE

            val titleColorResId = ThemeUtils.getThemeTextColorId(context)
            if (!config.searchSnapshot.isNullOrEmpty() && item.hasMatchColumns) {
                try {
                    contentView.text = SearchSnippetFormatter.formatString(
                        context,
                        item.matchedContent,
                        snippetHighlighter,
                        R.color.text_title_disabled,
                    )
                    titleView.text = SearchSnippetFormatter.formatString(
                        context,
                        item.matchedTitle,
                        snippetHighlighter,
                        titleColorResId,
                    )
                } catch (_: NullPointerException) {
                    titleView.text = StrUtils.notNullStr(item.title)
                    contentView.text = StrUtils.notNullStr(item.contentPreview)
                }
            } else {
                val newNoteText = context.getString(R.string.new_note_list)
                bindTitle(item.title, newNoteText, config.titleFontSize, titleColorResId)
                if (!config.isCondensed) {
                    val contentPreview = item.contentPreview
                    if (item.title.isEmpty() || item.title == contentPreview || item.title == newNoteText) {
                        contentView.visibility = View.GONE
                    } else {
                        contentView.text = ChecklistUtils.addChecklistSpansForRegexAndColor(
                            context,
                            SpannableStringBuilder(contentPreview),
                            ChecklistUtils.CHECKLIST_REGEX,
                            R.color.text_title_disabled,
                            true,
                        )
                    }
                }
            }
        }

        private fun bindTitle(title: String, newNoteText: String, fontSize: Int, colorResId: Int) {
            val context = itemView.context
            if (title.isEmpty()) {
                val untitled = SpannableString(newNoteText)
                untitled.setSpan(
                    TextAppearanceSpan(context, R.style.UntitledNoteAppearance),
                    0,
                    untitled.length,
                    SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                untitled.setSpan(
                    AbsoluteSizeSpan(fontSize, true),
                    0,
                    untitled.length,
                    SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                titleView.text = untitled
            } else {
                titleView.text = ChecklistUtils.addChecklistSpansForRegexAndColor(
                    context,
                    SpannableStringBuilder(title),
                    ChecklistUtils.CHECKLIST_REGEX,
                    colorResId,
                    true,
                )
            }
        }
    }

    companion object {
        const val PAYLOAD_ACTIVATED = "activated"

        @Volatile
        private var diffExecutorOverride: Executor? = null

        @VisibleForTesting
        @JvmStatic
        internal fun setDiffExecutorForTesting(executor: Executor?) {
            diffExecutorOverride = executor
        }

        private fun createDiffConfig(): AsyncDifferConfig<NoteListRow> {
            val builder = AsyncDifferConfig.Builder(DIFF_CALLBACK)
            diffExecutorOverride?.let { builder.setBackgroundThreadExecutor(it) }
            return builder.build()
        }

        @JvmField
        val DIFF_CALLBACK = object : DiffUtil.ItemCallback<NoteListRow>() {
            override fun areItemsTheSame(oldItem: NoteListRow, newItem: NoteListRow): Boolean =
                oldItem.item.simperiumKey == newItem.item.simperiumKey

            override fun areContentsTheSame(oldItem: NoteListRow, newItem: NoteListRow): Boolean =
                oldItem == newItem

            override fun getChangePayload(oldItem: NoteListRow, newItem: NoteListRow): Any? =
                if (oldItem.item == newItem.item &&
                    oldItem.displayConfig == newItem.displayConfig &&
                    oldItem.isPendingSync == newItem.isPendingSync &&
                    oldItem.isActivated != newItem.isActivated
                ) {
                    PAYLOAD_ACTIVATED
                } else {
                    null
                }
        }

        internal fun dateMillisForSortOrder(item: NoteListItem, sortOrder: Int): Long? = when (sortOrder) {
            PrefUtils.DATE_CREATED_ASCENDING,
            PrefUtils.DATE_CREATED_DESCENDING -> item.creationDateMillis

            PrefUtils.DATE_MODIFIED_ASCENDING,
            PrefUtils.DATE_MODIFIED_DESCENDING -> item.modificationDateMillis

            PrefUtils.ALPHABETICAL_ASCENDING,
            PrefUtils.ALPHABETICAL_DESCENDING -> null

            else -> null
        }
    }
}
