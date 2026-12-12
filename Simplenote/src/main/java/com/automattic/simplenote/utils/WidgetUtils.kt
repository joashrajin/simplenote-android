package com.automattic.simplenote.utils

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.NoteListWidgetDark
import com.automattic.simplenote.NoteListWidgetLight
import com.automattic.simplenote.NoteWidgetDark
import com.automattic.simplenote.NoteWidgetLight
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat

object WidgetUtils {
    const val KEY_LIST_WIDGET_CLICK = "key_list_widget_click"
    const val KEY_WIDGET_CLICK = "key_widget_click"
    const val MINIMUM_HEIGHT_FOR_BUTTON = 150
    const val MINIMUM_WIDTH_FOR_BUTTON = 300
    private const val ACTION_NOTE_LIST_WIDGET_LAYOUT = ".action.NOTE_LIST_WIDGET_LAYOUT"
    private const val ACTION_NOTE_LIST_WIDGET_BUTTON = ".action.NOTE_LIST_WIDGET_BUTTON"
    private val WIDGET_CLICK_KEYS = arrayOf(KEY_WIDGET_CLICK, KEY_LIST_WIDGET_CLICK)

    /**
     * Must run before anything else reads [intent]'s extras. A widget's PendingIntent can carry a [Stat]
     * serialized by another build; when this build can't deserialize it, API 23-32 throw on the first
     * access to any extra (the whole bundle is unparcelled at once) and API 33+ on reading that value.
     * An unreadable click is dropped, so callers see no extra instead of crashing.
     *
     * @return true when every extra had to go (API 23 only), so the caller lost its other extras too.
     */
    @JvmStatic
    fun dropUnreadableWidgetClicks(intent: Intent): Boolean {
        for (key in WIDGET_CLICK_KEYS) {
            try {
                if (intent.hasExtra(key)) {
                    @Suppress("DEPRECATION")
                    intent.getSerializableExtra(key)
                }
            } catch (e: RuntimeException) {
                AppLog.add(AppLog.Type.ACTION, "Dropped unreadable widget extra $key: ${e.message}")
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                    // API 23 leaves the bundle half-read after the failure, so every later access would fail too.
                    intent.replaceExtras(Bundle())
                    return true
                }
                intent.removeExtra(key)
            }
        }
        return false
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

    @JvmStatic
    fun updateNoteWidgets(context: Context) {
        val appWidgetManager = AppWidgetManager.getInstance(context)
        updateWidgetProvider(
            context,
            appWidgetManager,
            NoteWidgetDark::class.java,
            NoteWidgetDark.KEY_WIDGET_IDS_DARK
        )
        updateWidgetProvider(
            context,
            appWidgetManager,
            NoteWidgetLight::class.java,
            NoteWidgetLight.KEY_WIDGET_IDS_LIGHT
        )
        updateWidgetProvider(
            context,
            appWidgetManager,
            NoteListWidgetDark::class.java,
            NoteListWidgetDark.KEY_LIST_WIDGET_IDS_DARK
        )
        updateWidgetProvider(
            context,
            appWidgetManager,
            NoteListWidgetLight::class.java,
            NoteListWidgetLight.KEY_LIST_WIDGET_IDS_LIGHT
        )
    }

    private fun updateWidgetProvider(
        context: Context,
        appWidgetManager: AppWidgetManager,
        provider: Class<*>,
        widgetIdsKey: String
    ) {
        val component = ComponentName(context, provider)
        val widgetIds = appWidgetManager.getAppWidgetIds(component)
        val updateIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
            .setComponent(component)
            .putExtra(widgetIdsKey, widgetIds)
        context.sendBroadcast(updateIntent)
    }
}
