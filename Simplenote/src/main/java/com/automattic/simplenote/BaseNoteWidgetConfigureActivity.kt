package com.automattic.simplenote

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.os.Bundle
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.CursorAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.os.BundleCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_WIDGET
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_NOTE_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_SIGN_IN_TAPPED
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_WIDGET_CLICK
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.simperium.Simperium
import com.simperium.client.Bucket.ObjectCursor
import com.simperium.client.User
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
    private var mDialog: AlertDialog? = null
    private var mSearchJob: Job? = null
    private var mSelectionJob: Job? = null
    private var mSelectionKey: String? = null
    private var mCurrentQuery: String = ""
    private var mSearchInput: EditText? = null
    private var mListView: ListView? = null
    private var mEmptyState: View? = null
    private var mEmptyMessage: TextView? = null
    private var mEmptyActionButton: MaterialButton? = null
    private var mErrorState: View? = null

    /** The picker or sign-in dialog's window, for the app lock to cover. */
    val dialogWindow: Window?
        get() = mDialog?.window

    @Inject
    lateinit var notesRepository: NotesRepository

    @Inject
    lateinit var simperium: Simperium

    override fun onCreate(savedInstanceState: Bundle?) {
        WidgetUtils.dropUnreadableWidgetClicks(intent)
        super.onCreate(savedInstanceState)
        DisplayUtils.disableScreenshotsIfLocked(this)

        // Set the result to CANCELED.  This will cause the widget host to cancel
        // out of the widget placement if the user presses the back button.
        setResult(RESULT_CANCELED)

        setContentView(R.layout.note_widget_configure)

        // Verify user authentication.
        val user = simperium.user

        if (user.status == User.Status.NOT_AUTHORIZED) {
            showSignInDialog()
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

        showPickerDialog()
        savedInstanceState?.getString(STATE_SELECTION_KEY)?.let(::selectNote)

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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SELECTION_KEY, mSelectionKey)
    }

    override fun onResume() {
        super.onResume()
        DisplayUtils.disableScreenshotsIfLocked(this)
        mDialog?.window?.let { DisplayUtils.disableScreenshotsIfLocked(it) }
    }

    override fun onDestroy() {
        super.onDestroy()

        mSearchJob?.cancel()
        mSearchJob = null
        mSelectionJob?.cancel()
        mSelectionJob = null
        mDialog?.setOnDismissListener(null)
        mDialog?.dismiss()
        mDialog = null

        // The dialog's CursorAdapter never closes its cursor, which leaked on every configure
        // pass; the activity owns the cursor from delivery until here.
        mNotesAdapter?.swapCursor(null)
        mDialogCursor?.close()
        mDialogCursor = null
    }

    private fun showSignInDialog() {
        val context = ContextThemeWrapper(
            this@BaseNoteWidgetConfigureActivity,
            PrefUtils.getStyleWidgetDialog(this@BaseNoteWidgetConfigureActivity)
        )
        mDialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.note_widget_sign_in_title)
            .setMessage(R.string.log_in_add_widget)
            .setPositiveButton(R.string.note_widget_sign_in_action) { _, _ -> openAppToSignIn() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnDismissListener { finish() }
            .create()
            .apply {
                window?.let { DisplayUtils.disableScreenshotsIfLocked(it) }
                show()
            }
    }

    // Not the login screen directly: after a rejected login the app first warns about unsynced notes and logs out.
    private fun openAppToSignIn() {
        val appIntent = IntentUtils.maybeAliasedIntent(this).apply {
            putExtra(KEY_WIDGET_CLICK, NOTE_WIDGET_SIGN_IN_TAPPED)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        startActivity(appIntent)
        finish()
    }

    // Leaving to write a note cancels the configuration, and a widget still being placed is then removed.
    private val canCreateNote: Boolean
        get() = intent.hasExtra(KEY_WIDGET_CLICK)

    private fun showPickerDialog() {
        val context = ContextThemeWrapper(
            this@BaseNoteWidgetConfigureActivity,
            PrefUtils.getStyleWidgetDialog(this@BaseNoteWidgetConfigureActivity)
        )
        val builder = MaterialAlertDialogBuilder(context)
        @SuppressLint("InflateParams")
        val layout = LayoutInflater.from(context).inflate(R.layout.note_widget_configure_list, null)
        val searchInput = layout.findViewById<EditText>(R.id.search_input)
        val searchClear = layout.findViewById<ImageButton>(R.id.search_clear)
        val list = layout.findViewById<ListView>(R.id.list)
        val emptyState = layout.findViewById<View>(R.id.empty_state)
        val emptyMessage = layout.findViewById<TextView>(R.id.empty_message)
        val emptyActionButton = layout.findViewById<MaterialButton>(R.id.empty_action_button)
        val errorState = layout.findViewById<View>(R.id.error_state)
        val retryButton = layout.findViewById<MaterialButton>(R.id.retry_button)

        mSearchInput = searchInput
        mListView = list
        mEmptyState = emptyState
        mEmptyMessage = emptyMessage
        mEmptyActionButton = emptyActionButton
        mErrorState = errorState

        mNotesAdapter = NotesCursorAdapter(this@BaseNoteWidgetConfigureActivity, null)
        list.adapter = mNotesAdapter

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                searchClear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                if (query != mCurrentQuery) {
                    mCurrentQuery = query
                    val debounceMs = if (query.isEmpty()) 0L else NoteListViewModel.SEARCH_DEBOUNCE_MS
                    loadNotes(query, debounceMs = debounceMs)
                }
            }
        })

        searchClear.setOnClickListener {
            searchInput.setText("")
        }

        retryButton.setOnClickListener {
            loadNotes(mCurrentQuery)
        }

        builder.setView(layout)
            .setTitle(R.string.select_note)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnDismissListener { finish() }
        if (canCreateNote) {
            builder.setNeutralButton(R.string.note_widget_new_note) { _, _ -> launchCreateNewNote() }
        }
        mDialog = builder.create().apply {
            window?.let { DisplayUtils.disableScreenshotsIfLocked(it) }
            show()
        }

        loadNotes("")
    }

    private fun loadNotes(query: String, debounceMs: Long = 0L) {
        mSearchJob?.cancel()
        val rawSearch = query.trim().takeIf { it.isNotEmpty() }
        val request = WidgetStreams.widgetPickerRequest(this, rawSearch)
        mSearchJob = lifecycleScope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            val result = notesRepository.search(request)
            if (!isActive || isFinishing || isDestroyed) {
                if (result is NoteQueryResult.Notes) {
                    result.cursor.close()
                }
                return@launch
            }

            if (result is NoteQueryResult.Notes) {
                val previousCursor = mNotesAdapter?.swapCursor(result.cursor)
                if (previousCursor != null && previousCursor !== result.cursor) {
                    previousCursor.close()
                }
                mDialogCursor = result.cursor

                if (result.cursor.count == 0) {
                    showEmptyState(isSearchActive = rawSearch != null)
                } else {
                    mListView?.visibility = View.VISIBLE
                    mEmptyState?.visibility = View.GONE
                    mErrorState?.visibility = View.GONE
                }
            } else {
                val previousCursor = mNotesAdapter?.swapCursor(null)
                previousCursor?.close()
                mDialogCursor = null
                mListView?.visibility = View.GONE
                mEmptyState?.visibility = View.GONE
                mErrorState?.visibility = View.VISIBLE
            }
        }
    }

    private fun showEmptyState(isSearchActive: Boolean) {
        mListView?.visibility = View.GONE
        mErrorState?.visibility = View.GONE
        mEmptyState?.visibility = View.VISIBLE
        mEmptyActionButton?.visibility = if (isSearchActive || canCreateNote) View.VISIBLE else View.GONE
        if (isSearchActive) {
            mEmptyMessage?.setText(R.string.note_widget_empty_no_matches)
            mEmptyActionButton?.setText(R.string.note_widget_clear_search)
            mEmptyActionButton?.setOnClickListener {
                mSearchInput?.setText("")
            }
        } else {
            mEmptyMessage?.setText(R.string.empty_notes_widget)
            mEmptyActionButton?.setText(R.string.empty_notes_search_button_default)
            mEmptyActionButton?.setOnClickListener {
                launchCreateNewNote()
            }
        }
    }

    private fun launchCreateNewNote() {
        val newNoteIntent = IntentUtils.maybeAliasedIntent(this).apply {
            action = NoteListFragment.ACTION_NEW_NOTE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        startActivity(newNoteIntent)
        finish()
    }

    private fun selectNote(key: String?) {
        if (mSelectionJob?.isActive == true) {
            return
        }
        if (key == null) {
            Toast.makeText(this, R.string.open_note_error, Toast.LENGTH_SHORT).show()
            return
        }
        mSelectionKey = key
        mSelectionJob = lifecycleScope.launch {
            try {
                val note = notesRepository.getNote(key)
                if (isFinishing || isDestroyed) {
                    return@launch
                }
                if (note == null) {
                    Toast.makeText(this@BaseNoteWidgetConfigureActivity, R.string.open_note_error, Toast.LENGTH_SHORT)
                        .show()
                } else {
                    showNoteOnWidget(note)
                }
            } finally {
                mSelectionJob = null
                mSelectionKey = null
            }
        }
    }

    private class NoteRowViewHolder(
        val titleTextView: TextView,
        val contentTextView: TextView,
        var key: String? = null,
    )

    private inner class NotesCursorAdapter(
        context: Context,
        cursor: ObjectCursor<Note>?
    ) : CursorAdapter(context, cursor, 0) {

        private var titleColumnIndex: Int = -1
        private var contentPreviewColumnIndex: Int = -1

        init {
            updateColumnIndices(cursor)
        }

        override fun swapCursor(newCursor: Cursor?): Cursor? {
            updateColumnIndices(newCursor)
            return super.swapCursor(newCursor)
        }

        private fun updateColumnIndices(cursor: Cursor?) {
            titleColumnIndex = cursor?.getColumnIndex(Note.TITLE_INDEX_NAME) ?: -1
            contentPreviewColumnIndex = cursor?.getColumnIndex(Note.CONTENT_PREVIEW_INDEX_NAME) ?: -1
        }

        override fun newView(context: Context, cursor: Cursor, parent: ViewGroup): View {
            val view = LayoutInflater.from(context).inflate(
                PrefUtils.getLayoutWidgetListItem(context, ThemeUtils.isLightTheme(context)),
                parent,
                false
            )
            val holder = NoteRowViewHolder(
                titleTextView = view.findViewById(R.id.note_title),
                contentTextView = view.findViewById(R.id.note_content),
            )
            view.tag = holder
            view.setOnClickListener {
                selectNote(holder.key)
            }
            return view
        }

        override fun bindView(view: View, context: Context, cursor: Cursor) {
            val holder = view.tag as NoteRowViewHolder
            holder.key = (cursor as ObjectCursor<*>).simperiumKey
            val title = if (titleColumnIndex >= 0) cursor.getString(titleColumnIndex).orEmpty() else ""
            val snippet = if (contentPreviewColumnIndex >= 0) {
                cursor.getString(contentPreviewColumnIndex).orEmpty()
            } else {
                ""
            }

            // Populate fields with extracted properties
            holder.titleTextView.text = title
            var snippetSpan = SpannableStringBuilder(snippet)
            snippetSpan = ChecklistUtils.addChecklistSpansForRegexAndColor(
                context,
                snippetSpan,
                ChecklistUtils.CHECKLIST_REGEX,
                R.color.text_title_disabled,
                true
            ) as SpannableStringBuilder
            holder.contentTextView.text = snippetSpan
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
        private const val STATE_SELECTION_KEY = "selection_key"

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
