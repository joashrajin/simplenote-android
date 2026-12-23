package com.automattic.simplenote

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.VisibleForTesting
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class NoteWidgetDarkConfigureActivity : BaseNoteWidgetConfigureActivity() {
    override val isLight: Boolean = false
    override val titleColorRes: Int = R.color.text_title_dark

    companion object {
        @JvmStatic
        @VisibleForTesting
        fun createNoteClickPendingIntent(context: Context, appWidgetId: Int, intent: Intent): PendingIntent =
            BaseNoteWidgetConfigureActivity.createNoteClickPendingIntent(context, appWidgetId, intent)
    }
}
