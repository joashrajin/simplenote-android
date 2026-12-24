package com.automattic.simplenote

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CursorAdapter
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.os.BundleCompat
import androidx.preference.PreferenceManager
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_WIDGET
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_NOTE_TAPPED
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_WIDGET_CLICK
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.simperium.Simperium
import com.simperium.client.Bucket.ObjectCursor
import com.simperium.client.User
import javax.inject.Inject

abstract class BaseNoteWidgetConfigureActivity : AppCompatActivity() {
    protected abstract val isLight: Boolean

    @get:ColorRes
    protected abstract val titleColorRes: Int

    private var mWidgetManager: AppWidgetManager? = null
    private var mNotesAdapter: NotesCursorAdapter? = null
    private var mDialogCursor: ObjectCursor<Note>? = null
    private var mRemoteViews: RemoteViews? = null
    private var mAppWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    @Inject
    lateinit var notesRepository: NotesRepository

    @Inject
    lateinit var simperium: Simperium

    override fun onCreate(savedInstanceState: Bundle?) {
        WidgetUtils.dropUnreadableWidgetClicks(intent)
        super.onCreate(savedInstanceState)

        // Set the result to CANCELED.  This will cause the widget host to cancel
        // out of the widget placement if the user presses the back button.
        setResult(RESULT_CANCELED)

        setContentView(R.layout.note_widget_configure)

        // Verify user authentication.
        val user = simperium.user

        if (user.status == User.Status.NOT_AUTHORIZED) {
            Toast.makeText(
                this@BaseNoteWidgetConfigureActivity,
                R.string.log_in_add_widget,
                Toast.LENGTH_LONG
            ).show()
            finish()
            return
        }

        // Get widget information
        mWidgetManager = AppWidgetManager.getInstance(this@BaseNoteWidgetConfigureActivity)
        mRemoteViews = RemoteViews(
            packageName,
            PrefUtils.getLayoutWidget(this@BaseNoteWidgetConfigureActivity, isLight)
        )
        val intent = intent
        val extras = intent.extras

        if (extras != null) {
            mAppWidgetId = extras.getInt(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID
            )
        }

        if (mAppWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        showDialog()

        if (intent.hasExtra(KEY_WIDGET_CLICK) && extras != null &&
            BundleCompat.getSerializable(extras, KEY_WIDGET_CLICK, AnalyticsTracker.Stat::class.java) ==
            NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED
        ) {
            AnalyticsTracker.track(
                NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED,
                CATEGORY_WIDGET,
                "note_widget_note_not_found_tapped"
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()

        // The dialog's CursorAdapter never closes its cursor, which leaked on every configure
        // pass; the activity owns the cursor from delivery until here.
        mDialogCursor?.close()
        mDialogCursor = null
    }

    private fun showDialog() {
        WidgetStreams.search(this, notesRepository, WidgetStreams.widgetListRequest(this)) { result ->
            if (result is NoteQueryResult.Notes) {
                showDialog(result.cursor)
            } else {
                finish()
            }
        }
    }

    private fun showDialog(cursor: ObjectCursor<Note>) {
        mDialogCursor = cursor

        val context = ContextThemeWrapper(
            this@BaseNoteWidgetConfigureActivity,
            PrefUtils.getStyleWidgetDialog(this@BaseNoteWidgetConfigureActivity)
        )
        val builder = MaterialAlertDialogBuilder(context)
        @SuppressLint("InflateParams")
        val layout = LayoutInflater.from(context).inflate(R.layout.note_widget_configure_list, null)
        val list = layout.findViewById<ListView>(R.id.list)
        mNotesAdapter = NotesCursorAdapter(this@BaseNoteWidgetConfigureActivity, cursor)
        list.adapter = mNotesAdapter

        builder.setView(layout)
            .setTitle(R.string.select_note)
            .setOnDismissListener { finish() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .show()
    }

    private inner class NotesCursorAdapter(
        context: Context,
        private val mCursor: ObjectCursor<Note>
    ) : CursorAdapter(context, mCursor, 0) {

        override fun newView(context: Context, cursor: Cursor, parent: ViewGroup): View {
            return LayoutInflater.from(context).inflate(
                PrefUtils.getLayoutWidgetListItem(context, ThemeUtils.isLightTheme(context)),
                parent,
                false
            )
        }

        override fun getItem(position: Int): Note? {
            mCursor.moveToPosition(position)
            return mCursor.getObject()
        }

        override fun bindView(view: View, context: Context, cursor: Cursor) {
            view.tag = cursor.position
            val titleTextView = view.findViewById<TextView>(R.id.note_title)
            val contentTextView = view.findViewById<TextView>(R.id.note_content)
            var title = ""
            var snippet = ""

            if (cursor.getColumnIndexOrThrow(Note.TITLE_INDEX_NAME) > -1) {
                title = cursor.getString(cursor.getColumnIndexOrThrow(Note.TITLE_INDEX_NAME)) ?: ""
            }

            if (cursor.getColumnIndexOrThrow(Note.CONTENT_PREVIEW_INDEX_NAME) > -1) {
                snippet = cursor.getString(cursor.getColumnIndexOrThrow(Note.CONTENT_PREVIEW_INDEX_NAME)) ?: ""
            }

            // Populate fields with extracted properties
            titleTextView.text = title
            var snippetSpan = SpannableStringBuilder(snippet)
            snippetSpan = ChecklistUtils.addChecklistSpansForRegexAndColor(
                context,
                snippetSpan,
                ChecklistUtils.CHECKLIST_REGEX,
                R.color.text_title_disabled,
                true
            ) as SpannableStringBuilder
            contentTextView.text = snippetSpan

            view.setOnClickListener { v ->
                // Get the selected note
                val note = mNotesAdapter?.getItem(v.tag as Int)
                // Too long to read, or gone since the list was read.
                if (note == null) {
                    Toast.makeText(this@BaseNoteWidgetConfigureActivity, R.string.open_note_error, Toast.LENGTH_SHORT)
                        .show()
                } else {
                    showNoteOnWidget(note)
                }
            }
        }
    }

    /** Links [note] to the widget being configured, shows it there and finishes the configuration. */
    @VisibleForTesting
    internal fun showNoteOnWidget(note: Note) {
        // Store link between note and widget in SharedPreferences
        val preferences = PreferenceManager.getDefaultSharedPreferences(this)
        preferences.edit {
            putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + mAppWidgetId, note.simperiumKey)
        }

        // Prepare bundle for NoteEditorActivity
        val arguments = Bundle().apply {
            putBoolean(NoteEditorFragment.ARG_IS_FROM_WIDGET, true)
            putString(NoteEditorFragment.ARG_ITEM_ID, note.simperiumKey)
            putBoolean(NoteEditorFragment.ARG_MARKDOWN_ENABLED, note.isMarkdownEnabled)
            putBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED, note.isPreviewEnabled)
        }

        // Create intent to navigate to selected note on widget click
        val intent = Intent(this, NoteEditorActivity::class.java).apply {
            putExtras(arguments)
            putExtra(KEY_WIDGET_CLICK, NOTE_WIDGET_NOTE_TAPPED)
            flags = WidgetUtils.OPEN_NOTE_FLAGS
        }
        val pendingIntent = createNoteClickPendingIntent(this, mAppWidgetId, intent)

        // Body is everything after the title line; title text is never searched for
        val noteTitle = note.title
        var content = note.contentAfterTitleLine
        if (content.startsWith(Note.NEW_LINE)) {
            content = content.substring(1)
        }

        val remoteViews = mRemoteViews ?: return
        // Set widget content
        remoteViews.setOnClickPendingIntent(R.id.widget_layout, pendingIntent)
        remoteViews.setTextViewText(R.id.widget_text, noteTitle)
        remoteViews.setTextColor(
            R.id.widget_text,
            resources.getColor(titleColorRes, theme)
        )
        remoteViews.setTextViewText(R.id.widget_text_title, noteTitle)
        remoteViews.setTextColor(
            R.id.widget_text_title,
            resources.getColor(titleColorRes, theme)
        )
        var contentSpan = SpannableStringBuilder(WidgetUtils.capWidgetContent(content))
        contentSpan = ChecklistUtils.addChecklistUnicodeSpansForRegex(
            contentSpan,
            ChecklistUtils.CHECKLIST_REGEX
        ) as SpannableStringBuilder
        remoteViews.setTextViewText(R.id.widget_text_content, contentSpan)
        mWidgetManager?.let { widgetManager ->
            // A reconfigured widget may already be wide: pick the layout its width calls for, as an update does.
            WidgetUtils.applyNoteWidgetWidth(remoteViews, widgetManager.getAppWidgetOptions(mAppWidgetId))
            widgetManager.updateAppWidget(mAppWidgetId, remoteViews)
        }

        // Set the result as successful
        val resultValue = Intent().apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, mAppWidgetId)
        }
        setResult(RESULT_OK, resultValue)
        finish()
    }

    companion object {
        @JvmStatic
        @VisibleForTesting
        fun createNoteClickPendingIntent(context: Context, appWidgetId: Int, intent: Intent): PendingIntent {
            return PendingIntent.getActivity(
                context,
                appWidgetId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
