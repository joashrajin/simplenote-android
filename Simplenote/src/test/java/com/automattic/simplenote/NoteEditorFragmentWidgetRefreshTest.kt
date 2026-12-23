package com.automattic.simplenote

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorFragmentWidgetRefreshTest {

    @Test
    fun openingNoteEditorWithoutEditsEmitsZeroWidgetBroadcasts() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)

        val widgetManager = AppWidgetManager.getInstance(application)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        widgetManager.bindAppWidgetIdIfAllowed(55, ComponentName(application, NoteWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(56, ComponentName(application, NoteListWidgetDark::class.java))

        // Stop the coordinator so this test isolates NoteEditorFragment's own lifecycle
        // and verifies it no longer triggers unconditional WidgetUtils.updateNoteWidgets calls.
        application.widgetRefreshCoordinator.stop()
        val note = application.mBuckets.notes.newObject("editor-readonly-note")
        note.content = "Read only note\nBody"
        note.save()
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(application).clearBroadcastIntents()

        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, "editor-readonly-note")
        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        shadowOf(Looper.getMainLooper()).idle()
        val broadcastsDuringSetup = shadowOf(application).broadcastIntents.filter {
            it.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE
        }
        controller.destroy()
        assertTrue(
            "Expected zero ACTION_APPWIDGET_UPDATE broadcasts on NoteEditorFragment.onCreate, got " +
                "${broadcastsDuringSetup.size}",
            broadcastsDuringSetup.isEmpty(),
        )
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
