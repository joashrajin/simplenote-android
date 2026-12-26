package com.automattic.simplenote

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteBlobTooBigException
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
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.WidgetUtils.EXTRA_DATA_ONLY_UPDATE
import com.automattic.simplenote.utils.WidgetUtils.MINIMUM_HEIGHT_FOR_BUTTON
import com.automattic.simplenote.utils.WidgetUtils.MINIMUM_WIDTH_FOR_BUTTON
import com.automattic.simplenote.utils.WidgetUtils.getNoteListWidgetButtonPendingIntent
import com.automattic.simplenote.utils.WidgetUtils.getNoteListWidgetLayoutPendingIntent
import com.simperium.client.Bucket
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
                if (extras.getBoolean(EXTRA_DATA_ONLY_UPDATE, false)) {
                    onDataOnlyUpdate(context, AppWidgetManager.getInstance(context), ids)
                } else {
                    this.onUpdate(context, AppWidgetManager.getInstance(context), ids)
                }
            }
        } else {
            super.onReceive(context, intent)
        }
    }

    internal open fun onDataOnlyUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val simperium = EntryPointAccessors
            .fromApplication(context.applicationContext, AppEntryPoint::class.java)
            .simperium()
        if (simperium.user.status == User.Status.NOT_AUTHORIZED) {
            onUpdate(context, appWidgetManager, appWidgetIds)
            return
        }
        appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetIds, R.id.widget_list)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        // The update asks the database for a note, which waits for a list being read, so it runs off Main.
        val pendingResult = goAsync()
        val update = Runnable {
            for (appWidgetId in appWidgetIds) {
                val appWidgetOptions = appWidgetManager.getAppWidgetOptions(appWidgetId)
                updateWidget(context, appWidgetManager, appWidgetId, appWidgetOptions)
            }
        }
        // There is no broadcast to keep alive in a direct call.
        if (pendingResult == null) update.run() else WidgetStreams.runAsync(pendingResult, update)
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
        val entryPoint = EntryPointAccessors
            .fromApplication(context.applicationContext, AppEntryPoint::class.java)
        val user = entryPoint.simperium().user
        // The query can wait long enough for a sign-out to get ahead, so the account is read again after it.
        // Restored notes that wait for their account are not loading: the list stays empty until it signs in.
        val hasNotes = user.status != User.Status.NOT_AUTHORIZED && !RestoredNotes.isAwaitingSignIn(context) &&
            hasNotes(entryPoint.notesBucket())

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
            // The empty view shows this while the list has no rows, so also while they are being read.
            val message = if (hasNotes) R.string.loading_notes else R.string.empty_notes_widget
            views.setTextViewText(R.id.widget_text, context.resources.getString(message))
        }

        // Also when signed out, so the previous account's rows are dropped before another account signs in.
        appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.widget_list)
        appWidgetManager.updateAppWidget(appWidgetId, views)
    }

    private fun hasNotes(bucket: Bucket<Note>): Boolean = try {
        Note.all(bucket).limit(1).execute().use { it.count > 0 }
    } catch (_: SQLiteBlobTooBigException) {
        // Which also says that there is a note.
        true
    }
}
