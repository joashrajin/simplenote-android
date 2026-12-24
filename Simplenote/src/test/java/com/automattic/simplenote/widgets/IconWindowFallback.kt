package com.automattic.simplenote.widgets

/**
 * The editor as on a platform whose layout watcher its text does not recognise: every move of an icon reaches the
 * layout, so only the checklists around the visible area keep theirs.
 */
fun <T : SimplenoteEditText> T.withIconWindow(): T =
    apply { setEditableFactory(IconQuietText.Factory("android.text.RenamedWatcher")) }
