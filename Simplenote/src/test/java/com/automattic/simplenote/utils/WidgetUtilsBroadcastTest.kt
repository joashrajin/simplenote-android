package com.automattic.simplenote.utils

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NoteListWidgetDark
import com.automattic.simplenote.NoteListWidgetLight
import com.automattic.simplenote.NoteWidgetDark
import com.automattic.simplenote.NoteWidgetLight
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WidgetUtilsBroadcastTest {
    @Test
    fun updateNoteWidgetsSendsZeroBroadcastsWhenNoWidgetsExist() {
        val sentIntents = mutableListOf<Intent>()
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val recordingContext = object : ContextWrapper(baseContext) {
            override fun sendBroadcast(intent: Intent) {
                sentIntents.add(intent)
            }
        }

        WidgetUtils.updateNoteWidgets(recordingContext)

        assertTrue(sentIntents.isEmpty())
    }

    @Test
    fun updateNoteWidgetsSendsExplicitComponentBroadcastsForAllFourActiveProviders() {
        val sentIntents = mutableListOf<Intent>()
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val widgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        val darkNoteId = 101
        val lightNoteId = 102
        val darkListId = 103
        val lightListId = 104
        widgetManager.bindAppWidgetIdIfAllowed(darkNoteId, ComponentName(baseContext, NoteWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(lightNoteId, ComponentName(baseContext, NoteWidgetLight::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(darkListId, ComponentName(baseContext, NoteListWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(lightListId, ComponentName(baseContext, NoteListWidgetLight::class.java))

        val recordingContext = object : ContextWrapper(baseContext) {
            override fun sendBroadcast(intent: Intent) {
                sentIntents.add(intent)
            }
        }

        WidgetUtils.updateNoteWidgets(recordingContext)

        assertEquals(4, sentIntents.size)

        val expected = listOf(
            Triple(NoteWidgetDark::class.java, NoteWidgetDark.KEY_WIDGET_IDS_DARK, intArrayOf(darkNoteId)),
            Triple(NoteWidgetLight::class.java, NoteWidgetLight.KEY_WIDGET_IDS_LIGHT, intArrayOf(lightNoteId)),
            Triple(NoteListWidgetDark::class.java, NoteListWidgetDark.KEY_LIST_WIDGET_IDS_DARK, intArrayOf(darkListId)),
            Triple(NoteListWidgetLight::class.java, NoteListWidgetLight.KEY_LIST_WIDGET_IDS_LIGHT, intArrayOf(lightListId)),
        )

        expected.forEachIndexed { index, (providerClass, idsKey, expectedIds) ->
            val intent = sentIntents[index]
            assertEquals(AppWidgetManager.ACTION_APPWIDGET_UPDATE, intent.action)
            assertEquals(ComponentName(recordingContext, providerClass), intent.component)
            assertArrayEquals(expectedIds, intent.getIntArrayExtra(idsKey))
        }
    }

    @Test
    fun updateNoteWidgetsSendsBroadcastsOnlyToProvidersWithActiveWidgetIds() {
        val sentIntents = mutableListOf<Intent>()
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val widgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        val darkNoteId = 201
        val lightListId = 202
        widgetManager.bindAppWidgetIdIfAllowed(darkNoteId, ComponentName(baseContext, NoteWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(lightListId, ComponentName(baseContext, NoteListWidgetLight::class.java))

        val recordingContext = object : ContextWrapper(baseContext) {
            override fun sendBroadcast(intent: Intent) {
                sentIntents.add(intent)
            }
        }

        WidgetUtils.updateNoteWidgets(recordingContext)

        assertEquals(2, sentIntents.size)
        assertEquals(ComponentName(recordingContext, NoteWidgetDark::class.java), sentIntents[0].component)
        assertArrayEquals(intArrayOf(darkNoteId), sentIntents[0].getIntArrayExtra(NoteWidgetDark.KEY_WIDGET_IDS_DARK))
        assertEquals(ComponentName(recordingContext, NoteListWidgetLight::class.java), sentIntents[1].component)
        assertArrayEquals(
            intArrayOf(lightListId),
            sentIntents[1].getIntArrayExtra(NoteListWidgetLight.KEY_LIST_WIDGET_IDS_LIGHT),
        )
    }
}
