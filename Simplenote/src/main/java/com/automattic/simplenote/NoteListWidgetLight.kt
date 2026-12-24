package com.automattic.simplenote

import android.widget.RemoteViewsService

class NoteListWidgetLight : BaseNoteListWidget() {
    override val isLight: Boolean = true
    override val titleColorRes: Int = R.color.text_title_light
    override val widgetIdsExtraKey: String = KEY_LIST_WIDGET_IDS_LIGHT
    override val serviceClass: Class<out RemoteViewsService> = NoteListWidgetLightService::class.java

    companion object {
        const val KEY_LIST_WIDGET_IDS_LIGHT: String = "key_list_widget_ids_light"
    }
}
