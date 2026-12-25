package com.automattic.simplenote

import android.app.Activity
import android.view.Window
import androidx.appcompat.widget.Toolbar

/**
 * Prepares the toolbar's items where they are. invalidateOptionsMenu() would rebuild them, which closes an open
 * overflow menu or search box, and opening the search again takes the focus from the note editor.
 */
internal fun Activity.prepareToolbarMenuAgain() {
    val menu = findViewById<Toolbar>(R.id.toolbar)?.menu ?: return
    // NotesActivity's preparation expects all of its items, so not before the menu is created.
    if (menu.findItem(R.id.menu_undo) != null) {
        onPreparePanel(Window.FEATURE_OPTIONS_PANEL, null, menu)
    }
}
