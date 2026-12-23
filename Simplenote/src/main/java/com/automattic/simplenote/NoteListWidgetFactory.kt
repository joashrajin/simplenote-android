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
import com.automattic.simplenote.models.readAgainWhileRowsChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_LIST_WIDGET_CLICK
import com.simperium.client.Bucket

class NoteListWidgetFactory(
    private val context: Context,
    intent: Intent,
) : RemoteViewsFactory {
    private var rows: List<Row> = emptyList()
    private val isLight: Boolean = intent.extras?.getBoolean(EXTRA_IS_LIGHT, true) ?: true

    @Synchronized
    override fun getCount(): Int = rows.size

    override fun getItemId(position: Int): Long = position.toLong()

    override fun getLoadingView(): RemoteViews? = null

    @Synchronized
    override fun getViewAt(position: Int): RemoteViews {
        @LayoutRes val layout = PrefUtils.getLayoutWidgetListItem(context, isLight)
        val views = RemoteViews(context.packageName, layout)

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

            val isCondensed = PrefUtils.getBoolPref(context, PrefUtils.PREF_CONDENSED_LIST, false)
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

    override fun getViewTypeCount(): Int = 1

    override fun hasStableIds(): Boolean = false

    override fun onCreate() = Unit

    /**
     * Copies what the rows show and closes the cursor at once. A Simperium cursor runs its query again for each window
     * of rows it loads, so one kept open shows other notes, or fails, once notes left the list or moved in it.
     */
    @Synchronized
    override fun onDataSetChanged() {
        // RemoteViewsService delivers onDataSetChanged on a binder thread, never Main, which is
        // what lets the blocking bridge stand in for the legacy synchronous query.
        val loaded = try {
            val repository = WidgetStreams.notesRepository(context)
            readAgainWhileRowsChange {
                val result = WidgetStreams.searchBlocking(repository, WidgetStreams.widgetListRequest(context))
                (result as? NoteQueryResult.Notes)?.cursor?.use(::readRows)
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

    /** Throws [IllegalStateException], which [readAgainWhileRowsChange] reads again on, if rows changed meanwhile. */
    private fun readRows(cursor: Bucket.ObjectCursor<Note>): List<Row> {
        val count = cursor.count
        val rows = LinkedHashMap<String, Row>()
        for (position in 0 until count) {
            check(cursor.moveToPosition(position)) { "Row $position of $count left the query" }
            val note = cursor.getObject()
            // A window loaded after a note moved up in the list has a row the one before it had.
            check(rows.put(note.simperiumKey, Row(note)) == null) { "Row $position repeats a note" }
        }
        return rows.values.toList()
    }

    private class Row(note: Note) {
        val key: String = note.simperiumKey
        val title: String = note.title
        val contentPreview: String = note.contentPreview
        val isPinned: Boolean = note.isPinned
        val isPublished: Boolean = note.isPublished
        val isMarkdownEnabled: Boolean = note.isMarkdownEnabled
        val isPreviewEnabled: Boolean = note.isPreviewEnabled
    }

    companion object {
        const val EXTRA_IS_LIGHT = "is_light"
    }
}
