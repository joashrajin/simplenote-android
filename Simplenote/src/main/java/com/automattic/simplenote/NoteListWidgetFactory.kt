package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import android.text.SpannableStringBuilder
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService.RemoteViewsFactory
import androidx.annotation.LayoutRes
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_NOTE_TAPPED
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteMarks
import com.automattic.simplenote.models.READ_RETRY_DELAY_MILLIS
import com.automattic.simplenote.models.readAgainWhileRowsChange
import com.automattic.simplenote.models.readOldIndexMarks
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_LIST_WIDGET_CLICK
import com.simperium.client.Bucket

class NoteListWidgetFactory(
    private val context: Context,
    intent: Intent,
    private val retryDelayMillis: Long = READ_RETRY_DELAY_MILLIS,
) : RemoteViewsFactory {
    private var rows: List<Row> = emptyList()
    private val isLight: Boolean = intent.extras?.getBoolean(EXTRA_IS_LIGHT, true) ?: true

    @LayoutRes
    private var itemLayoutRes: Int = defaultItemLayoutRes()
    private var isCondensed: Boolean = false

    @Synchronized
    override fun getCount(): Int = rows.size

    @Synchronized
    override fun getItemId(position: Int): Long = rows.getOrNull(position)?.stableId ?: position.toLong()

    override fun getLoadingView(): RemoteViews? = null

    @Synchronized
    override fun getViewAt(position: Int): RemoteViews {
        val views = RemoteViews(context.packageName, itemLayoutRes)

        val note = rows.getOrNull(position)
        if (note != null) {
            views.setTextViewText(R.id.note_title, note.title)
            var contentSpan = SpannableStringBuilder(note.contentPreview)
            contentSpan = ChecklistUtils.addChecklistUnicodeSpansForRegex(
                contentSpan,
                ChecklistUtils.CHECKLIST_REGEX,
            ) as SpannableStringBuilder
            views.setTextViewText(R.id.note_content, contentSpan)
            views.setViewVisibility(R.id.note_pinned, if (note.isPinned) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.note_published, if (note.isPublished) View.VISIBLE else View.GONE)
            views.setViewVisibility(
                R.id.note_status,
                if (note.isPinned || note.isPublished) View.VISIBLE else View.GONE,
            )

            views.setViewVisibility(R.id.note_content, if (isCondensed) View.GONE else View.VISIBLE)

            // Create intent to navigate to note editor on note list item click
            val intent = Intent(context, NoteEditorActivity::class.java).apply {
                putExtra(KEY_LIST_WIDGET_CLICK, NOTE_LIST_WIDGET_NOTE_TAPPED)
                putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, true)
                putExtra(NoteEditorFragment.ARG_ITEM_ID, note.key)
                putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, note.isMarkdownEnabled)
                putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, note.isPreviewEnabled)
                flags = WidgetUtils.OPEN_NOTE_FLAGS
            }
            views.setOnClickFillInIntent(R.id.widget_item, intent)
        }

        return views
    }

    private fun readStringColumn(cursor: Bucket.ObjectCursor<Note>, index: Int): String? =
        if (index >= 0 && !cursor.isNull(index)) cursor.getString(index) else null

    private fun readIntColumn(cursor: Bucket.ObjectCursor<Note>, index: Int): Int? =
        if (index >= 0 && !cursor.isNull(index)) cursor.getInt(index) else null

    private fun readBooleanColumn(cursor: Bucket.ObjectCursor<Note>, index: Int): Boolean? =
        readIntColumn(cursor, index)?.let { it != 0 }

    override fun getViewTypeCount(): Int = 1

    override fun hasStableIds(): Boolean = true

    override fun onCreate() = Unit

    /**
     * Copies what the rows show and closes the cursor at once. A Simperium cursor runs its query again for each window
     * of rows it loads, so one kept open shows other notes, or fails, once notes left the list or moved in it.
     */
    @Synchronized
    override fun onDataSetChanged() {
        if (RestoredNotes.isAwaitingSignIn(context)) {
            rows = emptyList()
            return
        }
        refreshCachedPreferences()
        // RemoteViewsService delivers onDataSetChanged on a binder thread, never Main, which is
        // what lets the blocking bridge stand in for the legacy synchronous query.
        val loaded = try {
            val repository = WidgetStreams.notesRepository(context)
            val request = WidgetStreams.widgetListRequest(context, limit = MAX_LIST_WIDGET_NOTES)
            val limit = request?.limit
            readAgainWhileRowsChange(retryDelayMillis) {
                val result = WidgetStreams.searchBlocking(repository, request)
                (result as? NoteQueryResult.Notes)?.cursor?.use { readRows(it, limit) }
            }
        } catch (exception: Exception) {
            // RemoteViewsService hands what onDataSetChanged throws to the default uncaught exception handler.
            Log.e(Simplenote.TAG, "Could not reload the note list widget's rows", exception)
            null
        }
        if (loaded != null) {
            rows = loaded
        }
    }

    @Synchronized
    override fun onDestroy() {
        rows = emptyList()
    }

    private fun defaultItemLayoutRes(): Int =
        if (isLight) R.layout.note_list_widget_item_light else R.layout.note_list_widget_item_dark

    private fun refreshCachedPreferences() {
        try {
            itemLayoutRes = PrefUtils.getLayoutWidgetListItem(context, isLight)
            isCondensed = PrefUtils.getBoolPref(context, PrefUtils.PREF_CONDENSED_LIST, false)
        } catch (_: RuntimeException) {
            itemLayoutRes = defaultItemLayoutRes()
            isCondensed = false
        }
    }

    /** Throws [IllegalStateException], which [readAgainWhileRowsChange] reads again on, if rows changed meanwhile. */
    private fun readRows(cursor: Bucket.ObjectCursor<Note>, limit: Int?): List<Row> {
        val count = if (limit != null && limit > 0) minOf(cursor.count, limit) else cursor.count
        val rows = LinkedHashMap<String, Row>(count.coerceAtLeast(0))
        val titleIndex = cursor.getColumnIndex(Note.TITLE_INDEX_NAME)
        val contentPreviewIndex = cursor.getColumnIndex(Note.CONTENT_PREVIEW_INDEX_NAME)
        val pinnedIndex = cursor.getColumnIndex(Note.PINNED_INDEX_NAME)
        val publishedIndex = cursor.getColumnIndex(Note.PUBLISHED_INDEX_NAME)
        val markdownIndex = cursor.getColumnIndex(Note.MARKDOWN_INDEX_NAME)
        val previewIndex = cursor.getColumnIndex(Note.PREVIEW_INDEX_NAME)

        val oldIndexMarks = lazy { readOldIndexMarks(cursor) }

        for (position in 0 until count) {
            check(cursor.moveToPosition(position)) { "Row $position of $count left the query" }
            val row = readRow(
                cursor = cursor,
                titleIndex = titleIndex,
                contentPreviewIndex = contentPreviewIndex,
                pinnedIndex = pinnedIndex,
                publishedIndex = publishedIndex,
                markdownIndex = markdownIndex,
                previewIndex = previewIndex,
                oldIndexMarks = oldIndexMarks,
            )
            // A window loaded after a note moved up in the list has a row the one before it had.
            check(rows.put(row.key, row) == null) { "Row $position repeats a note" }
        }
        return rows.values.toList()
    }

    private fun readRow(
        cursor: Bucket.ObjectCursor<Note>,
        titleIndex: Int,
        contentPreviewIndex: Int,
        pinnedIndex: Int,
        publishedIndex: Int,
        markdownIndex: Int,
        previewIndex: Int,
        oldIndexMarks: Lazy<Map<String, NoteMarks>?>,
    ): Row {
        val cursorKey = cursor.simperiumKey
        val cursorTitle = readStringColumn(cursor, titleIndex)
        val cursorContentPreview = readStringColumn(cursor, contentPreviewIndex)
        val cursorPinned = readBooleanColumn(cursor, pinnedIndex)
        val cursorPublished = readIntColumn(cursor, publishedIndex)?.let { it == Note.PUBLISHED_INDEX_PUBLISHED }
        val cursorMarkdown = readBooleanColumn(cursor, markdownIndex)
        val cursorPreview = readBooleanColumn(cursor, previewIndex)

        if (cursorKey != null && cursorTitle != null && cursorContentPreview != null && cursorPinned != null) {
            val lacksMarks = cursorPublished == null || cursorMarkdown == null || cursorPreview == null
            val marks = if (lacksMarks) oldIndexMarks.value?.let { it[cursorKey] ?: NoteMarks() } else null
            val isPublished = cursorPublished ?: marks?.let { it.publishedState == Note.PUBLISHED_INDEX_PUBLISHED }
            val isMarkdownEnabled = cursorMarkdown ?: marks?.isMarkdownEnabled
            val isPreviewEnabled = cursorPreview ?: marks?.isPreviewEnabled

            if (isPublished != null && isMarkdownEnabled != null && isPreviewEnabled != null) {
                return Row(
                    key = cursorKey,
                    title = cursorTitle,
                    contentPreview = cursorContentPreview,
                    isPinned = cursorPinned,
                    isPublished = isPublished,
                    isMarkdownEnabled = isMarkdownEnabled,
                    isPreviewEnabled = isPreviewEnabled,
                )
            }
        }

        val note = cursor.getObject()
        return Row(
            key = note?.simperiumKey ?: cursorKey.orEmpty(),
            title = note?.title ?: cursorTitle.orEmpty(),
            contentPreview = note?.contentPreview ?: cursorContentPreview.orEmpty(),
            isPinned = note?.isPinned == true,
            isPublished = note?.isPublished == true,
            isMarkdownEnabled = note?.isMarkdownEnabled == true,
            isPreviewEnabled = note?.isPreviewEnabled == true,
        )
    }

    private class Row(
        val key: String,
        val title: String,
        val contentPreview: String,
        val isPinned: Boolean,
        val isPublished: Boolean,
        val isMarkdownEnabled: Boolean,
        val isPreviewEnabled: Boolean,
    ) {
        val stableId: Long = stableIdForKey(key)
    }

    companion object {
        const val EXTRA_IS_LIGHT = "is_light"
        const val MAX_LIST_WIDGET_NOTES = 100

        internal fun stableIdForKey(key: String): Long {
            var hash = -0x340d631b7bdddcdbL
            for (index in key.indices) {
                hash = hash xor key[index].code.toLong()
                hash *= 0x100000001b3L
            }
            return hash
        }
    }
}
