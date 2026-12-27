package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.Executor

/** The note widgets are updated once the editor stops after saving, and not by the saves made while it is shown. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorWidgetRefreshTest {
    private val editor = SyncedEditor()
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val widget = ComponentName(application, NoteListWidgetDark::class.java)

    @Before
    fun setUp() {
        // Another screen stays started, so the app never leaves the screen, which updates the widgets too.
        Robolectric.buildActivity(Activity::class.java).create().start()
        val widgetManager = shadowOf(AppWidgetManager.getInstance(application))
        widgetManager.setAllowedToBindAppWidgets(true)
        AppWidgetManager.getInstance(application).bindAppWidgetIdIfAllowed(42, widget)
        // The update broadcasts are only counted. Delivered, the provider would run on another thread, where
        // Robolectric fails to show its views, and the exception would fail a later test. Opening the editor can
        // send one too.
        shadowOf(application).clearRegisteredReceivers()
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

    @Test
    fun aSaveStillWaitingWhenTheEditorStopsUpdatesTheWidgetsOnceStored() {
        val releaseStore = holdStores()
        editor.type(" typed")
        editor.controller.pause().stop()
        editor.idle()
        assertEquals("before it is stored", 0, widgetUpdates())

        releaseStore()
        assertOneUpdateOnceStored()
    }

    @Test
    fun theWidgetsAreUpdatedForASaveStoredAfterTheEditorIsDestroyed() {
        val releaseStore = holdStores()
        editor.type(" typed")
        editor.destroy()
        editor.idle()
        assertEquals("before it is stored", 0, widgetUpdates())

        releaseStore()
        assertOneUpdateOnceStored()
    }

    private fun assertOneUpdateOnceStored() {
        editor.waitUntil("the widgets are updated") { widgetUpdates() > 0 }
        editor.settle()

        assertEquals("Note typed", editor.storedContent())
        assertEquals(1, widgetUpdates())
    }

    private fun holdStores(): () -> Unit {
        val pool = ReflectionHelpers.getField<Executor>(editor.notes, "mExecutor")
        val held = ArrayList<Runnable>()
        ReflectionHelpers.setField(editor.notes, "mExecutor", Executor { held.add(it) })
        return {
            ReflectionHelpers.setField(editor.notes, "mExecutor", pool)
            held.forEach(pool::execute)
        }
    }

    private fun widgetUpdates() = shadowOf(application).broadcastIntents.count {
        it.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE && it.component == widget
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty("org.bouncycastle.bks.enable_v1")
        }
    }
}
