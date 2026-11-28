package com.automattic.simplenote

import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.TextAppearanceSpan
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.PrefUtils
import java.util.Calendar
import java.util.Objects

class NoteListAdapter(
    private val onItemClick: (Note, Int) -> Unit,
    private val onItemLongClick: (Note, Int) -> Boolean,
) : ListAdapter<Note, NoteListAdapter.NoteViewHolder>(NoteDiffCallback) {

    var isCondensed: Boolean = false
    var isSearching: Boolean = false
    var titleFontSize: Int = 16
    var previewFontSize: Int = 14
    var sortPreference: Int = PrefUtils.DATE_MODIFIED_DESCENDING
    var selectedNoteId: String? = null
    var selectedPositions: Set<Int> = emptySet()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NoteViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.note_list_row, parent, false)
        return NoteViewHolder(view)
    }

    fun getNote(position: Int): Note = getItem(position)

    override fun onBindViewHolder(holder: NoteViewHolder, position: Int) {
        val note = getItem(position)
        holder.bind(note, position)
    }

    inner class NoteViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val titleView: TextView = itemView.findViewById(R.id.note_title)
        private val contentView: TextView = itemView.findViewById(R.id.note_content)
        private val dateView: TextView = itemView.findViewById(R.id.note_date)
        private val sharedView: ImageView = itemView.findViewById(R.id.note_shared)
        private val pinnedView: ImageView = itemView.findViewById(R.id.note_pinned)
        private val publishedView: ImageView = itemView.findViewById(R.id.note_published)
        private val statusView: View = itemView.findViewById(R.id.note_status)

        init {
            itemView.setOnClickListener {
                val pos = adapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    onItemClick(getItem(pos), pos)
                }
            }
            itemView.setOnLongClickListener {
                val pos = adapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    onItemLongClick(getItem(pos), pos)
                } else false
            }
        }

        fun bind(note: Note, position: Int) {
            val isSelected = selectedPositions.contains(position) || (selectedNoteId != null && note.simperiumKey == selectedNoteId)
            itemView.isActivated = isSelected

            if (titleView.textSize != titleFontSize.toFloat()) {
                titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, titleFontSize.toFloat())
                contentView.setTextSize(TypedValue.COMPLEX_UNIT_SP, previewFontSize.toFloat())
                dateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, previewFontSize.toFloat())
            }

            contentView.visibility = if (isCondensed) View.GONE else View.VISIBLE

            val date = getDateByPreference(note, sortPreference)
            dateView.text = if (date != null) DateTimeUtils.getDateTextNumeric(date) else ""
            dateView.visibility = if (isSearching && date != null) View.VISIBLE else View.GONE

            val hasCollaborators = note.hasCollaborators()
            sharedView.visibility = if (!hasCollaborators || isSearching) View.GONE else View.VISIBLE

            val isPinned = note.isPinned
            pinnedView.visibility = if (!isPinned || isSearching) View.GONE else View.VISIBLE

            val isPublished = !note.publishedUrl.isNullOrEmpty()
            publishedView.visibility = if (!isPublished || isSearching) View.GONE else View.VISIBLE

            val showIcons = isPinned || isPublished || hasCollaborators
            val showDate = isSearching && date != null
            statusView.visibility = if (showIcons || showDate) View.VISIBLE else View.GONE

            val title = note.title
            if (TextUtils.isEmpty(title)) {
                val newNoteString = SpannableString(itemView.context.getString(R.string.new_note_list)).apply {
                    setSpan(
                        TextAppearanceSpan(itemView.context, R.style.UntitledNoteAppearance),
                        0,
                        length,
                        SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    setSpan(
                        AbsoluteSizeSpan(titleFontSize, true),
                        0,
                        length,
                        SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                titleView.text = newNoteString
            } else {
                var titleChecklistString = SpannableStringBuilder(title)
                titleChecklistString = ChecklistUtils.addChecklistSpansForRegexAndColor(
                    itemView.context,
                    titleChecklistString,
                    ChecklistUtils.CHECKLIST_REGEX,
                    R.color.gray_30,
                    true
                ) as SpannableStringBuilder
                titleView.text = titleChecklistString
            }

            var contentString = note.contentAfterTitleLine
            if (contentString.startsWith(Note.NEW_LINE)) {
                contentString = contentString.substring(1)
            }

            var contentChecklistString = SpannableStringBuilder(contentString)
            contentChecklistString = ChecklistUtils.addChecklistSpansForRegexAndColor(
                itemView.context,
                contentChecklistString,
                ChecklistUtils.CHECKLIST_REGEX,
                R.color.gray_30,
                true
            ) as SpannableStringBuilder

            contentView.text = contentChecklistString
        }

        private fun getDateByPreference(note: Note, pref: Int): Calendar? {
            return when (pref) {
                PrefUtils.DATE_CREATED_ASCENDING, PrefUtils.DATE_CREATED_DESCENDING -> note.creationDate
                else -> note.modificationDate
            }
        }
    }

    object NoteDiffCallback : DiffUtil.ItemCallback<Note>() {
        override fun areItemsTheSame(oldItem: Note, newItem: Note): Boolean =
            oldItem.simperiumKey == newItem.simperiumKey

        override fun areContentsTheSame(oldItem: Note, newItem: Note): Boolean =
            oldItem.content == newItem.content &&
                oldItem.isPinned == newItem.isPinned &&
                oldItem.publishedUrl == newItem.publishedUrl &&
                Objects.equals(oldItem.tags, newItem.tags) &&
                oldItem.modificationDate == newItem.modificationDate
    }
}
