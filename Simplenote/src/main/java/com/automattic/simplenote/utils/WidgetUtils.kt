package com.automattic.simplenote.utils

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.NoteListWidgetDark
import com.automattic.simplenote.NoteListWidgetLight
import com.automattic.simplenote.NoteWidgetDark
import com.automattic.simplenote.NoteWidgetLight
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat

object WidgetUtils {
    const val KEY_LIST_WIDGET_CLICK = "key_list_widget_click"
    const val KEY_WIDGET_CLICK = "key_widget_click"
    const val EXTRA_DATA_ONLY_UPDATE = "extra_data_only_update"
    const val MINIMUM_HEIGHT_FOR_BUTTON = 150
    const val MINIMUM_WIDTH_FOR_BUTTON = 300
    private const val MAXIMUM_WIDTH_FOR_NOTE_TITLE_ONLY = 200
    private const val ACTION_NOTE_LIST_WIDGET_LAYOUT = ".action.NOTE_LIST_WIDGET_LAYOUT"
    private const val ACTION_NOTE_LIST_WIDGET_BUTTON = ".action.NOTE_LIST_WIDGET_BUTTON"

    // Like DODROID-884: a huge note body in the RemoteViews overflows the binder transaction limit in
    // updateAppWidget, which crashes the app on every widget refresh. The widget shows a few dozen lines at most.
    const val MAX_WIDGET_CONTENT_CHARS = 4000

    // A note opens on top of the running app, so its note list stays below. NoteEditorActivity.close() keeps editors
    // that note links left there from coming back.
    const val OPEN_NOTE_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP

    /**
     * Drops a widget's click from [intent] if this build can't read it. A widget keeps the extras of the build that
     * drew it, and 2.40 wrote the click with a class name that only that build has. Call it before anything reads the
     * extras: Android 12 and older unpack them all at once, so any read would crash.
     *
     * @return whether it dropped a click. On Android 12 and older that can lose other extras too.
     */
    fun dropUnreadableWidgetClicks(intent: Intent): Boolean {
        var isDropped = false

        for (key in arrayOf(KEY_WIDGET_CLICK, KEY_LIST_WIDGET_CLICK)) {
            try {
                @Suppress("DEPRECATION")
                intent.getSerializableExtra(key)
            } catch (exception: RuntimeException) {
                AppLog.add(AppLog.Type.ACTION, "Dropped a widget click that can't be read ($key)")
                isDropped = true

                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                    // Android 6 leaves the extras half unpacked, and every later read of them fails.
                    intent.replaceExtras(Bundle())
                } else {
                    intent.removeExtra(key)
                }
            }
        }

        return isDropped
    }

    /** The start of a single-note widget's body, short enough for the RemoteViews update. */
    @JvmStatic
    fun capWidgetContent(content: String): String {
        if (content.length <= MAX_WIDGET_CONTENT_CHARS) return content
        var end = MAX_WIDGET_CONTENT_CHARS
        // Don't split an emoji's surrogate pair at the cut.
        if (Character.isHighSurrogate(content[end - 1])) end--
        return content.substring(0, end)
    }

    @JvmStatic
    fun getNoteListWidgetLayoutPendingIntent(context: Context, appWidgetId: Int, click: Stat): PendingIntent =
        getNoteListWidgetPendingIntent(context, appWidgetId, buildNoteListWidgetLayoutIntent(context, click))

    @JvmStatic
    fun getNoteListWidgetButtonPendingIntent(context: Context, appWidgetId: Int, click: Stat?): PendingIntent =
        getNoteListWidgetPendingIntent(context, appWidgetId, buildNoteListWidgetButtonIntent(context, click))

    @JvmStatic
    @VisibleForTesting
    fun buildNoteListWidgetLayoutIntent(context: Context, click: Stat): Intent =
        buildNoteListWidgetIntent(context, ACTION_NOTE_LIST_WIDGET_LAYOUT, click)

    @JvmStatic
    @VisibleForTesting
    fun buildNoteListWidgetButtonIntent(context: Context, click: Stat?): Intent =
        buildNoteListWidgetIntent(context, ACTION_NOTE_LIST_WIDGET_BUTTON, click)

    private fun buildNoteListWidgetIntent(context: Context, action: String, click: Stat?): Intent {
        val intent = IntentUtils.maybeAliasedIntent(context)
        intent.action = context.packageName + action
        if (click != null) {
            intent.putExtra(KEY_LIST_WIDGET_CLICK, click)
        }
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        return intent
    }

    private fun getNoteListWidgetPendingIntent(context: Context, appWidgetId: Int, intent: Intent): PendingIntent =
        PendingIntent.getActivity(
            context,
            appWidgetId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /**
     * Shows a single-note widget's title and body when it is wider than 200dp, and only its title otherwise.
     * Every path that sends a note widget a full layout (an update or a (re)configuration) applies it.
     */
    @JvmStatic
    fun applyNoteWidgetWidth(views: RemoteViews, appWidgetOptions: Bundle) {
        if (appWidgetOptions.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH) > MAXIMUM_WIDTH_FOR_NOTE_TITLE_ONLY) {
            views.setViewVisibility(R.id.widget_text, View.GONE)
            views.setViewVisibility(R.id.widget_text_title, View.VISIBLE)
            views.setViewVisibility(R.id.widget_text_content, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.widget_text, View.VISIBLE)
            views.setViewVisibility(R.id.widget_text_title, View.GONE)
            views.setViewVisibility(R.id.widget_text_content, View.GONE)
        }
    }

    @JvmStatic
    fun updateNoteWidgets(context: Context) {
        updateNoteWidgets(context, changedNoteKeys = null, isDataOnly = false)
    }

    @JvmStatic
    fun updateNoteWidgets(
        context: Context,
        changedNoteKeys: Set<String>?,
        isDataOnly: Boolean = false
    ) {
        val appWidgetManager = AppWidgetManager.getInstance(context)
        updateSingleNoteWidgetProvider(
            context,
            appWidgetManager,
            NoteWidgetDark::class.java,
            NoteWidgetDark.KEY_WIDGET_IDS_DARK,
            changedNoteKeys
        )
        updateSingleNoteWidgetProvider(
            context,
            appWidgetManager,
            NoteWidgetLight::class.java,
            NoteWidgetLight.KEY_WIDGET_IDS_LIGHT,
            changedNoteKeys
        )
        updateListWidgetProvider(
            context,
            appWidgetManager,
            NoteListWidgetDark::class.java,
            NoteListWidgetDark.KEY_LIST_WIDGET_IDS_DARK,
            isDataOnly
        )
        updateListWidgetProvider(
            context,
            appWidgetManager,
            NoteListWidgetLight::class.java,
            NoteListWidgetLight.KEY_LIST_WIDGET_IDS_LIGHT,
            isDataOnly
        )
    }

    private fun updateSingleNoteWidgetProvider(
        context: Context,
        appWidgetManager: AppWidgetManager,
        provider: Class<*>,
        widgetIdsKey: String,
        changedNoteKeys: Set<String>?
    ) {
        val component = ComponentName(context, provider)
        val allWidgetIds = appWidgetManager.getAppWidgetIds(component)
        if (allWidgetIds.isEmpty()) {
            return
        }
        val widgetIds = if (changedNoteKeys == null) {
            allWidgetIds
        } else {
            allWidgetIds.filter { appWidgetId ->
                val boundKey = PrefUtils.getStringPref(context, PrefUtils.PREF_NOTE_WIDGET_NOTE + appWidgetId)
                boundKey != null && boundKey in changedNoteKeys
            }.toIntArray()
        }
        if (widgetIds.isEmpty()) {
            return
        }
        val updateIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
            .setComponent(component)
            .putExtra(widgetIdsKey, widgetIds)
        context.sendBroadcast(updateIntent)
    }

    private fun updateListWidgetProvider(
        context: Context,
        appWidgetManager: AppWidgetManager,
        provider: Class<*>,
        widgetIdsKey: String,
        isDataOnly: Boolean
    ) {
        val component = ComponentName(context, provider)
        val widgetIds = appWidgetManager.getAppWidgetIds(component)
        if (widgetIds.isEmpty()) {
            return
        }
        val updateIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
            .setComponent(component)
            .putExtra(widgetIdsKey, widgetIds)
        if (isDataOnly) {
            updateIntent.putExtra(EXTRA_DATA_ONLY_UPDATE, true)
        }
        context.sendBroadcast(updateIntent)
    }
}
