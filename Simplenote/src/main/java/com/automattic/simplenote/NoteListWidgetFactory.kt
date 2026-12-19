package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import android.text.SpannableStringBuilder
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService.RemoteViewsFactory
import androidx.annotation.LayoutRes
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_NOTE_TAPPED
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_LIST_WIDGET_CLICK
import com.simperium.client.Bucket

class NoteListWidgetFactory(
    private val context: Context,
    intent: Intent,
) : RemoteViewsFactory {
    private var cursor: Bucket.ObjectCursor<Note>? = null
    private val isLight: Boolean = intent.extras?.getBoolean(EXTRA_IS_LIGHT, true) ?: true

    @Synchronized
    override fun getCount(): Int {
        // Defensively check if the cursor is null or closed.
        // This prevents a NullPointerException if getCount() is called before
        // onDataSetChanged() has finished initializing the cursor.
        val currentCursor = cursor
        if (currentCursor == null || currentCursor.isClosed) {
            return 0
        }
        return currentCursor.count
    }

    override fun getItemId(position: Int): Long = position.toLong()

    override fun getLoadingView(): RemoteViews? = null

    @Synchronized
    override fun getViewAt(position: Int): RemoteViews {
        @LayoutRes val layout = PrefUtils.getLayoutWidgetListItem(context, isLight)
        val views = RemoteViews(context.packageName, layout)

        val currentCursor = cursor
        if (currentCursor != null && !currentCursor.isClosed && currentCursor.moveToPosition(position)) {
            val titleIndex = currentCursor.getColumnIndex(Note.TITLE_INDEX_NAME)
            val contentPreviewIndex = currentCursor.getColumnIndex(Note.CONTENT_PREVIEW_INDEX_NAME)
            val pinnedIndex = currentCursor.getColumnIndex(Note.PINNED_INDEX_NAME)
            val publishedIndex = currentCursor.getColumnIndex(Note.PUBLISHED_INDEX_NAME)
            val markdownIndex = currentCursor.getColumnIndex(Note.MARKDOWN_INDEX_NAME)
            val previewIndex = currentCursor.getColumnIndex(Note.PREVIEW_INDEX_NAME)

            val cursorKey = currentCursor.simperiumKey
            val cursorTitle = readStringColumn(currentCursor, titleIndex)
            val cursorContentPreview = readStringColumn(currentCursor, contentPreviewIndex)
            val cursorPinned = readBooleanColumn(currentCursor, pinnedIndex)
            val cursorPublished = readBooleanColumn(currentCursor, publishedIndex)
            val cursorMarkdown = readBooleanColumn(currentCursor, markdownIndex)
            val cursorPreview = readBooleanColumn(currentCursor, previewIndex)

            val needsFallback = cursorKey == null ||
                cursorTitle == null ||
                cursorContentPreview == null ||
                cursorPinned == null ||
                cursorPublished == null ||
                cursorMarkdown == null ||
                cursorPreview == null

            val note = if (needsFallback) currentCursor.getObject() else null

            val key = if (needsFallback) note?.simperiumKey ?: cursorKey else cursorKey
            val title = if (needsFallback) note?.title ?: cursorTitle.orEmpty() else cursorTitle!!
            val contentPreview = if (needsFallback) {
                note?.contentPreview ?: cursorContentPreview.orEmpty()
            } else {
                cursorContentPreview!!
            }
            val isPinned = if (needsFallback) note?.isPinned == true else cursorPinned!!
            val isPublished = if (needsFallback) note?.isPublished == true else cursorPublished!!
            val isMarkdownEnabled = if (needsFallback) note?.isMarkdownEnabled == true else cursorMarkdown!!
            val isPreviewEnabled = if (needsFallback) note?.isPreviewEnabled == true else cursorPreview!!

            views.setTextViewText(R.id.note_title, title)
            var contentSpan = SpannableStringBuilder(contentPreview)
            contentSpan = ChecklistUtils.addChecklistUnicodeSpansForRegex(
                contentSpan,
                ChecklistUtils.CHECKLIST_REGEX,
            ) as SpannableStringBuilder
            views.setTextViewText(R.id.note_content, contentSpan)
            views.setViewVisibility(R.id.note_pinned, if (isPinned) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.note_published, if (isPublished) View.VISIBLE else View.GONE)
            views.setViewVisibility(
                R.id.note_status,
                if (isPinned || isPublished) View.VISIBLE else View.GONE,
            )

            val isCondensed = PrefUtils.getBoolPref(context, PrefUtils.PREF_CONDENSED_LIST, false)
            views.setViewVisibility(R.id.note_content, if (isCondensed) View.GONE else View.VISIBLE)

            // Create intent to navigate to note editor on note list item click
            val intent = Intent(context, NoteEditorActivity::class.java).apply {
                putExtra(KEY_LIST_WIDGET_CLICK, NOTE_LIST_WIDGET_NOTE_TAPPED)
                putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, true)
                putExtra(NoteEditorFragment.ARG_ITEM_ID, key)
                putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, isMarkdownEnabled)
                putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, isPreviewEnabled)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            views.setOnClickFillInIntent(R.id.widget_item, intent)
        }

        return views
    }

    private fun readStringColumn(cursor: Bucket.ObjectCursor<Note>, index: Int): String? =
        if (index >= 0 && !cursor.isNull(index)) cursor.getString(index) else null

    private fun readBooleanColumn(cursor: Bucket.ObjectCursor<Note>, index: Int): Boolean? =
        if (index >= 0 && !cursor.isNull(index)) cursor.getInt(index) != 0 else null

    override fun getViewTypeCount(): Int = 1

    override fun hasStableIds(): Boolean = false

    override fun onCreate() = Unit

    @Synchronized
    override fun onDataSetChanged() {
        // RemoteViewsService delivers onDataSetChanged on a binder thread, never Main, which is
        // what lets the blocking bridge stand in for the legacy synchronous query.
        val repository = WidgetStreams.notesRepository(context)
        val result = WidgetStreams.searchBlocking(repository, WidgetStreams.widgetListRequest(context))
        if (result is NoteQueryResult.Notes) {
            val candidate = result.cursor
            val previousCursor = cursor
            cursor = candidate
            previousCursor?.close()
        }
    }

    @Synchronized
    override fun onDestroy() {
        cursor?.close()
        cursor = null
    }

    companion object {
        const val EXTRA_IS_LIGHT = "is_light"
    }
}
