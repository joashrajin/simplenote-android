package com.automattic.simplenote

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_WIDGET
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_DELETED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_FIRST_ADDED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_LAST_DELETED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_NOTE_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_WIDGET_SIGN_IN_TAPPED
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_WIDGET_CLICK
import com.simperium.client.User
import dagger.hilt.android.EntryPointAccessors

abstract class BaseNoteWidget : AppWidgetProvider() {
    protected abstract val isLight: Boolean

    @get:ColorRes
    protected abstract val titleColorRes: Int

    protected abstract val widgetIdsExtraKey: String
    protected abstract val configureActivityClass: Class<out Activity>

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context != null && intent?.extras != null && intent.hasExtra(widgetIdsExtraKey)) {
            val ids = intent.extras?.getIntArray(widgetIdsExtraKey)
            onUpdate(context, AppWidgetManager.getInstance(context), ids)
        } else {
            super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context?, appWidgetManager: AppWidgetManager?, appWidgetIds: IntArray?) {
        // The note read behind each update ran synchronously on Main; goAsync keeps the
        // broadcast alive while the whole update runs on IO instead.
        if (context == null || appWidgetManager == null || appWidgetIds == null) return
        val pendingResult = goAsync()
        WidgetStreams.runAsync(pendingResult) {
            for (appWidgetId in appWidgetIds) {
                val appWidgetOptions = appWidgetManager.getAppWidgetOptions(appWidgetId)
                updateWidget(context, appWidgetManager, appWidgetId, appWidgetOptions)
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context?,
        appWidgetManager: AppWidgetManager?,
        appWidgetId: Int,
        newOptions: Bundle?
    ) {
        if (context == null || appWidgetManager == null || newOptions == null) return
        val views = RemoteViews(context.packageName, PrefUtils.getLayoutWidget(context, isLight))
        WidgetUtils.applyNoteWidgetWidth(views, newOptions)
        appWidgetManager.partiallyUpdateAppWidget(appWidgetId, views)
    }

    override fun onDeleted(context: Context?, appWidgetIds: IntArray?) {
        if (context != null && appWidgetIds != null && appWidgetIds.isNotEmpty()) {
            PreferenceManager.getDefaultSharedPreferences(context).edit {
                for (appWidgetId in appWidgetIds) {
                    remove(PrefUtils.PREF_NOTE_WIDGET_NOTE + appWidgetId)
                }
            }
        }
        AnalyticsTracker.track(
            NOTE_WIDGET_DELETED,
            CATEGORY_WIDGET,
            "note_widget_deleted"
        )
    }

    override fun onEnabled(context: Context?) {
        AnalyticsTracker.track(
            NOTE_WIDGET_FIRST_ADDED,
            CATEGORY_WIDGET,
            "note_widget_first_added"
        )
    }

    override fun onDisabled(context: Context?) {
        AnalyticsTracker.track(
            NOTE_WIDGET_LAST_DELETED,
            CATEGORY_WIDGET,
            "note_widget_last_deleted"
        )
    }

    private fun updateWidget(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        appWidgetOptions: Bundle
    ) {
        // Get widget views
        val views = RemoteViews(context.packageName, PrefUtils.getLayoutWidget(context, isLight))
        WidgetUtils.applyNoteWidgetWidth(views, appWidgetOptions)

        // Verify user authentication
        val simperium = EntryPointAccessors
            .fromApplication(context.applicationContext, AppEntryPoint::class.java)
            .simperium()
        val user = simperium.user

        if (user.status == User.Status.NOT_AUTHORIZED) {
            // Create intent to navigate to notes activity which redirects to login on widget click
            val intent = IntentUtils.maybeAliasedIntent(context).apply {
                putExtra(KEY_WIDGET_CLICK, NOTE_WIDGET_SIGN_IN_TAPPED)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                appWidgetId,
                intent,
                PendingIntent.FLAG_IMMUTABLE
            )

            views.setOnClickPendingIntent(R.id.widget_layout, pendingIntent)
            views.setTextViewText(R.id.widget_text, context.resources.getString(R.string.log_in_use_widget))
            views.setTextColor(R.id.widget_text, context.resources.getColor(titleColorRes, context.theme))
            views.setTextViewText(R.id.widget_text_title, context.resources.getString(R.string.log_in_use_widget))
            views.setTextColor(R.id.widget_text_title, context.resources.getColor(titleColorRes, context.theme))
            views.setViewVisibility(R.id.widget_text_content, View.GONE)
        } else {
            // Get note id from SharedPreferences
            val key = PrefUtils.getStringPref(context, PrefUtils.PREF_NOTE_WIDGET_NOTE + appWidgetId) ?: ""

            if (key.isNotEmpty()) {
                val repository = WidgetStreams.notesRepository(context)
                val updatedNote = WidgetStreams.getNoteBlocking(repository, key)

                if (updatedNote != null && !updatedNote.isDeleted) {
                    // Prepare bundle for NoteEditorActivity
                    val arguments = Bundle().apply {
                        putBoolean(NoteEditorFragment.ARG_IS_FROM_WIDGET, true)
                        putString(NoteEditorFragment.ARG_ITEM_ID, updatedNote.simperiumKey)
                        putBoolean(NoteEditorFragment.ARG_MARKDOWN_ENABLED, updatedNote.isMarkdownEnabled)
                        putBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED, updatedNote.isPreviewEnabled)
                    }

                    // Create intent to navigate to selected note on widget click
                    val intent = Intent(context, NoteEditorActivity::class.java).apply {
                        putExtras(arguments)
                        putExtra(KEY_WIDGET_CLICK, NOTE_WIDGET_NOTE_TAPPED)
                        flags = WidgetUtils.OPEN_NOTE_FLAGS
                    }
                    val pendingIntent = PendingIntent.getActivity(
                        context,
                        appWidgetId,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )

                    // Body is everything after the title line; title text is never searched for
                    val title = updatedNote.title
                    var content = updatedNote.contentAfterTitleLine
                    if (content.startsWith(Note.NEW_LINE)) {
                        content = content.substring(1)
                    }

                    // Set widget content
                    views.setOnClickPendingIntent(R.id.widget_layout, pendingIntent)
                    views.setTextViewText(R.id.widget_text, title)
                    views.setTextColor(R.id.widget_text, context.resources.getColor(titleColorRes, context.theme))
                    views.setTextViewText(R.id.widget_text_title, title)
                    views.setTextColor(R.id.widget_text_title, context.resources.getColor(titleColorRes, context.theme))
                    var contentSpan = SpannableStringBuilder(WidgetUtils.capWidgetContent(content))
                    contentSpan = ChecklistUtils.addChecklistUnicodeSpansForRegex(
                        contentSpan,
                        ChecklistUtils.CHECKLIST_REGEX
                    ) as SpannableStringBuilder
                    views.setTextViewText(R.id.widget_text_content, contentSpan)
                } else if (updatedNote != null && updatedNote.isDeleted) {
                    bindUnavailableState(
                        context = context,
                        views = views,
                        appWidgetId = appWidgetId,
                        titleRes = R.string.note_widget_in_trash,
                        subtitleRes = R.string.note_widget_tap_to_select
                    )
                } else {
                    bindUnavailableState(
                        context = context,
                        views = views,
                        appWidgetId = appWidgetId,
                        titleRes = R.string.note_not_found,
                        subtitleRes = null
                    )
                }
            } else {
                bindUnavailableState(
                    context = context,
                    views = views,
                    appWidgetId = appWidgetId,
                    titleRes = R.string.note_not_found,
                    subtitleRes = null
                )
            }
        }

        appWidgetManager.updateAppWidget(appWidgetId, views)
    }

    private fun bindUnavailableState(
        context: Context,
        views: RemoteViews,
        appWidgetId: Int,
        @StringRes titleRes: Int,
        @StringRes subtitleRes: Int?
    ) {
        // Create intent to navigate to widget configure activity on widget click
        val intent = Intent(context, configureActivityClass).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(KEY_WIDGET_CLICK, NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED)
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            appWidgetId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = context.resources.getString(titleRes)
        val titleColor = context.resources.getColor(titleColorRes, context.theme)
        views.setOnClickPendingIntent(R.id.widget_layout, pendingIntent)
        views.setTextViewText(R.id.widget_text, title)
        views.setTextColor(R.id.widget_text, titleColor)
        views.setTextViewText(R.id.widget_text_title, title)
        views.setTextColor(R.id.widget_text_title, titleColor)
        if (subtitleRes != null) {
            views.setTextViewText(R.id.widget_text_content, context.resources.getString(subtitleRes))
        } else {
            views.setViewVisibility(R.id.widget_text_content, View.GONE)
        }
    }
}
