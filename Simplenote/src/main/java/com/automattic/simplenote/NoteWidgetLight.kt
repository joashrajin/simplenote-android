package com.automattic.simplenote

import android.app.Activity

class NoteWidgetLight : BaseNoteWidget() {
    override val isLight: Boolean = true
    override val titleColorRes: Int = R.color.text_title_light
    override val widgetIdsExtraKey: String = KEY_WIDGET_IDS_LIGHT
    override val configureActivityClass: Class<out Activity> = NoteWidgetLightConfigureActivity::class.java

    companion object {
        const val KEY_WIDGET_IDS_LIGHT: String = "key_widget_ids_light"
    }
}
