package com.automattic.simplenote.widgets

import android.app.Application
import android.view.LayoutInflater
import android.widget.ImageView
import androidx.appcompat.view.ContextThemeWrapper
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteListWidgetItemAccessibilityTest {
    @Test
    fun widgetItemStatusIconsUseTheirOwnLabels() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Style_Default)
        val inflater = LayoutInflater.from(context)

        listOf(
            R.layout.note_list_widget_item_light,
            R.layout.note_list_widget_item_light_monospace,
            R.layout.note_list_widget_item_light_serif,
            R.layout.note_list_widget_item_dark,
            R.layout.note_list_widget_item_dark_monospace,
            R.layout.note_list_widget_item_dark_serif
        ).forEach { layoutId ->
            val row = inflater.inflate(layoutId, null)
            val pinned = row.findViewById<ImageView>(R.id.note_pinned)
            val published = row.findViewById<ImageView>(R.id.note_published)
            val layoutName = context.resources.getResourceName(layoutId)

            assertEquals(layoutName, context.getString(R.string.pinned), pinned.contentDescription)
            assertEquals(layoutName, context.getString(R.string.published), published.contentDescription)
        }
    }
}
