package com.automattic.simplenote

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.annotation.ColorRes
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_WIDGET
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_BUTTON_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_DELETED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_FIRST_ADDED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_LAST_DELETED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_SIGN_IN_TAPPED
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat.NOTE_LIST_WIDGET_TAPPED
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils.MINIMUM_HEIGHT_FOR_BUTTON
import com.automattic.simplenote.utils.WidgetUtils.MINIMUM_WIDTH_FOR_BUTTON
import com.automattic.simplenote.utils.WidgetUtils.getNoteListWidgetButtonPendingIntent
import com.automattic.simplenote.utils.WidgetUtils.getNoteListWidgetLayoutPendingIntent
import com.simperium.client.Bucket.ObjectCursor
import com.simperium.client.User
import dagger.hilt.android.EntryPointAccessors

abstract class BaseNoteListWidget : AppWidgetProvider() {
    protected abstract val isLight: Boolean

    @get:ColorRes
    protected abstract val titleColorRes: Int

    protected abstract val widgetIdsExtraKey: String
    protected abstract val serviceClass: Class<out RemoteViewsService>

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val views = RemoteViews(context.packageName, PrefUtils.getLayoutWidgetList(context, isLight))

        val simperium = EntryPointAccessors
            .fromApplication(context.applicationContext, AppEntryPoint::class.java)
            .simperium()
        if (simperium.user.status == User.Status.AUTHORIZED) {
            resizeWidget(context, newOptions, views)
        }

        appWidgetManager.partiallyUpdateAppWidget(appWidgetId, views)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        AnalyticsTracker.track(
            NOTE_LIST_WIDGET_DELETED,
            CATEGORY_WIDGET,
            "note_list_widget_deleted"
        )
    }

    override fun onEnabled(context: Context) {
        AnalyticsTracker.track(
            NOTE_LIST_WIDGET_FIRST_ADDED,
            CATEGORY_WIDGET,
            "note_list_widget_first_added"
        )
    }

    override fun onDisabled(context: Context) {
        AnalyticsTracker.track(
            NOTE_LIST_WIDGET_LAST_DELETED,
            CATEGORY_WIDGET,
            "note_list_widget_last_deleted"
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        val extras = intent.extras
        if (extras != null && intent.hasExtra(widgetIdsExtraKey)) {
            val ids = extras.getIntArray(widgetIdsExtraKey)
            if (ids != null) {
                this.onUpdate(context, AppWidgetManager.getInstance(context), ids)
            }
        } else {
            super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        // The note-count query behind each update ran synchronously on Main; goAsync keeps the
        // broadcast alive while the whole update runs on IO instead.
        val pendingResult = goAsync()
        WidgetStreams.runAsync(pendingResult) {
            for (appWidgetId in appWidgetIds) {
                val appWidgetOptions = appWidgetManager.getAppWidgetOptions(appWidgetId)
                updateWidget(context, appWidgetManager, appWidgetId, appWidgetOptions)
            }
        }
    }

    private fun resizeWidget(context: Context, appWidgetOptions: Bundle, views: RemoteViews) {
        // Show/Hide add button based on widget height and width
        if (appWidgetOptions.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) > MINIMUM_HEIGHT_FOR_BUTTON &&
            appWidgetOptions.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH) > MINIMUM_WIDTH_FOR_BUTTON
        ) {
            views.setViewPadding(
                R.id.widget_list,
                0,
                0,
                0,
                context.resources.getDimensionPixelSize(R.dimen.note_list_item_padding_bottom_button_widget)
            )
            views.setViewVisibility(R.id.widget_button, View.VISIBLE)
        } else {
            views.setViewPadding(R.id.widget_list, 0, 0, 0, 0)
            views.setViewVisibility(R.id.widget_button, View.GONE)
        }
    }

    @SuppressLint("UnspecifiedImmutableFlag")
    private fun updateWidget(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        appWidgetOptions: Bundle
    ) {
        val views = RemoteViews(context.packageName, PrefUtils.getLayoutWidgetList(context, isLight))
        resizeWidget(context, appWidgetOptions, views)

        // Verify user authentication
        val simperium = EntryPointAccessors
            .fromApplication(context.applicationContext, AppEntryPoint::class.java)
            .simperium()
        val user = simperium.user

        if (user.status == User.Status.NOT_AUTHORIZED) {
            // Create intent to navigate to notes activity which redirects to login on widget click
            views.setOnClickPendingIntent(
                R.id.widget_layout,
                getNoteListWidgetLayoutPendingIntent(context, appWidgetId, NOTE_LIST_WIDGET_SIGN_IN_TAPPED)
            )

            // Reset intent to navigate to note editor on note list add button click
            // to navigate to notes activity, which redirects to login/signup
            views.setOnClickPendingIntent(
                R.id.widget_button,
                getNoteListWidgetButtonPendingIntent(context, appWidgetId, null)
            )

            views.setTextViewText(R.id.widget_text, context.resources.getString(R.string.log_in_use_widget))
            views.setTextColor(R.id.widget_text, context.resources.getColor(titleColorRes, context.theme))
            views.setViewVisibility(R.id.widget_text, View.VISIBLE)
            views.setViewVisibility(R.id.widget_list, View.GONE)
            views.setViewVisibility(R.id.widget_button, View.GONE)
        } else {
            val repository = WidgetStreams.notesRepository(context)
            val result = WidgetStreams.searchBlocking(repository, WidgetStreams.widgetListRequest(context))
            var hasNotes = false

            if (result is NoteQueryResult.Notes) {
                val cursor: ObjectCursor<Note> = result.cursor
                try {
                    hasNotes = cursor.count > 0
                } finally {
                    cursor.close()
                }
            }

            if (hasNotes) {
                // Create intent to navigate to notes activity on widget click while loading
                views.setOnClickPendingIntent(
                    R.id.widget_layout,
                    getNoteListWidgetLayoutPendingIntent(context, appWidgetId, NOTE_LIST_WIDGET_TAPPED)
                )

                // Create intent for note list widget service
                val intent = Intent(context, serviceClass)
                intent.putExtra(NoteListWidgetFactory.EXTRA_IS_LIGHT, isLight)
                intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                views.setRemoteAdapter(R.id.widget_list, intent)

                // Create intent to navigate to note editor on note list item click
                val intentItem = Intent(context, NoteEditorActivity::class.java)
                val pendingIntentItem: PendingIntent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.getActivity(
                        context,
                        appWidgetId,
                        intentItem,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                    )
                } else {
                    // Pre-S PendingIntents are mutable by default, which this template requires so each
                    // row's fillInIntent can merge; FLAG_MUTABLE cannot be passed below API 31.
                    PendingIntent.getActivity(context, appWidgetId, intentItem, PendingIntent.FLAG_UPDATE_CURRENT)
                }
                views.setPendingIntentTemplate(R.id.widget_list, pendingIntentItem)

                // Create intent to navigate to note editor on note list add button click
                views.setOnClickPendingIntent(
                    R.id.widget_button,
                    getNoteListWidgetButtonPendingIntent(context, appWidgetId, NOTE_LIST_WIDGET_BUTTON_TAPPED)
                )

                views.setEmptyView(R.id.widget_list, R.id.widget_text)
                views.setTextColor(
                    R.id.widget_text,
                    context.resources.getColor(titleColorRes, context.theme)
                )
                views.setTextViewText(R.id.widget_text, context.resources.getString(R.string.empty_notes_widget))
                views.setViewVisibility(R.id.widget_text, View.GONE)
                views.setViewVisibility(R.id.widget_list, View.VISIBLE)
            } else {
                // Create intent to navigate to notes activity on widget click
                views.setOnClickPendingIntent(
                    R.id.widget_layout,
                    getNoteListWidgetLayoutPendingIntent(context, appWidgetId, NOTE_LIST_WIDGET_TAPPED)
                )

                // Create intent to navigate to note editor on note list add button click
                views.setOnClickPendingIntent(
                    R.id.widget_button,
                    getNoteListWidgetButtonPendingIntent(context, appWidgetId, NOTE_LIST_WIDGET_BUTTON_TAPPED)
                )

                views.setTextColor(
                    R.id.widget_text,
                    context.resources.getColor(titleColorRes, context.theme)
                )
                views.setTextViewText(R.id.widget_text, context.resources.getString(R.string.empty_notes_widget))
                views.setViewVisibility(R.id.widget_text, View.VISIBLE)
                views.setViewVisibility(R.id.widget_list, View.GONE)
            }
        }

        appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.widget_list)
        appWidgetManager.updateAppWidget(appWidgetId, views)
    }
}
