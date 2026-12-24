package com.automattic.simplenote

import android.app.Activity

class NoteWidgetDark : BaseNoteWidget() {
    override val isLight: Boolean = false
    override val titleColorRes: Int = R.color.text_title_dark
    override val widgetIdsExtraKey: String = KEY_WIDGET_IDS_DARK
    override val configureActivityClass: Class<out Activity> = NoteWidgetDarkConfigureActivity::class.java

    companion object {
        const val KEY_WIDGET_IDS_DARK: String = "key_widget_ids_dark"
    }
}
