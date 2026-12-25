package com.automattic.simplenote

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The note widgets are updated once the editor stops after saving, and not by the saves made while it is shown. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorWidgetRefreshTest {
    private val editor = SyncedEditor()
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val widget = ComponentName(application, NoteListWidgetDark::class.java)

    @Before
    fun setUp() {
        val widgetManager = shadowOf(AppWidgetManager.getInstance(application))
        widgetManager.setAllowedToBindAppWidgets(true)
        AppWidgetManager.getInstance(application).bindAppWidgetIdIfAllowed(42, widget)
        editor.open("Note")
        shadowOf(application).clearBroadcastIntents()
    }

    @After
    fun tearDown() = editor.close()

    @Test
    fun stoppingAfterTypingUpdatesTheWidgetsOnce() {
        editor.type(" typed")
        editor.settle()
        assertEquals("while shown", 0, widgetUpdates())

        editor.controller.pause().stop()

        assertEquals(1, widgetUpdates())
    }

    @Test
    fun stoppingWithoutASaveLeavesTheWidgets() {
        editor.controller.pause().stop()

        assertEquals(0, widgetUpdates())
    }

    private fun widgetUpdates() = shadowOf(application).broadcastIntents.count {
        it.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE && it.component == widget
    }
}
