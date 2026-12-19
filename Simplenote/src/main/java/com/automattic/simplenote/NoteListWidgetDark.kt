package com.automattic.simplenote

import android.widget.RemoteViewsService

class NoteListWidgetDark : BaseNoteListWidget() {
    override val isLight: Boolean = false
    override val titleColorRes: Int = R.color.text_title_dark
    override val widgetIdsExtraKey: String = KEY_LIST_WIDGET_IDS_DARK
    override val serviceClass: Class<out RemoteViewsService> = NoteListWidgetDarkService::class.java

    companion object {
        const val KEY_LIST_WIDGET_IDS_DARK: String = "key_list_widget_ids_dark"
    }
}
