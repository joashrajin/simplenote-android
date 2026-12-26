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
    fun updateNoteWidgetsSendsZeroBroadcastsWhenAllProvidersHaveEmptyIds() {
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
    fun updateNoteWidgetsSendsBroadcastsOnlyToProvidersWithNonEmptyIds() {
        val sentIntents = mutableListOf<Intent>()
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val appWidgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(appWidgetManager).setAllowedToBindAppWidgets(true)

        val darkSingleComponent = ComponentName(baseContext, NoteWidgetDark::class.java)
        val lightListComponent = ComponentName(baseContext, NoteListWidgetLight::class.java)
        appWidgetManager.bindAppWidgetIdIfAllowed(11, darkSingleComponent)
        appWidgetManager.bindAppWidgetIdIfAllowed(22, lightListComponent)
        appWidgetManager.bindAppWidgetIdIfAllowed(23, lightListComponent)

        val recordingContext = object : ContextWrapper(baseContext) {
            override fun sendBroadcast(intent: Intent) {
                sentIntents.add(intent)
            }
        }

        WidgetUtils.updateNoteWidgets(recordingContext)

        assertEquals(2, sentIntents.size)

        val darkSingleIntent = sentIntents[0]
        assertEquals(AppWidgetManager.ACTION_APPWIDGET_UPDATE, darkSingleIntent.action)
        assertEquals(darkSingleComponent, darkSingleIntent.component)
        assertArrayEquals(intArrayOf(11), darkSingleIntent.getIntArrayExtra(NoteWidgetDark.KEY_WIDGET_IDS_DARK))

        val lightListIntent = sentIntents[1]
        assertEquals(AppWidgetManager.ACTION_APPWIDGET_UPDATE, lightListIntent.action)
        assertEquals(lightListComponent, lightListIntent.component)
        assertArrayEquals(
            intArrayOf(22, 23),
            lightListIntent.getIntArrayExtra(NoteListWidgetLight.KEY_LIST_WIDGET_IDS_LIGHT)
        )
    }

    @Test
    fun updateNoteWidgetsSendsExplicitComponentBroadcastsForAllFourProviders() {
        val sentIntents = mutableListOf<Intent>()
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val appWidgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(appWidgetManager).setAllowedToBindAppWidgets(true)

        val expected = listOf(
            Triple(NoteWidgetDark::class.java, NoteWidgetDark.KEY_WIDGET_IDS_DARK, intArrayOf(31)),
            Triple(NoteWidgetLight::class.java, NoteWidgetLight.KEY_WIDGET_IDS_LIGHT, intArrayOf(32)),
            Triple(NoteListWidgetDark::class.java, NoteListWidgetDark.KEY_LIST_WIDGET_IDS_DARK, intArrayOf(33, 34)),
            Triple(NoteListWidgetLight::class.java, NoteListWidgetLight.KEY_LIST_WIDGET_IDS_LIGHT, intArrayOf(35)),
        )
        expected.forEach { (providerClass, _, ids) ->
            ids.forEach { appWidgetManager.bindAppWidgetIdIfAllowed(it, ComponentName(baseContext, providerClass)) }
        }

        val recordingContext = object : ContextWrapper(baseContext) {
            override fun sendBroadcast(intent: Intent) {
                sentIntents.add(intent)
            }
        }

        WidgetUtils.updateNoteWidgets(recordingContext)

        assertEquals(4, sentIntents.size)
        expected.forEachIndexed { index, (providerClass, idsKey, ids) ->
            val intent = sentIntents[index]
            assertEquals(AppWidgetManager.ACTION_APPWIDGET_UPDATE, intent.action)
            assertEquals(ComponentName(recordingContext, providerClass), intent.component)
            assertArrayEquals(ids, intent.getIntArrayExtra(idsKey))
        }
    }

    @Test
    fun updateNoteWidgetsFiltersSingleNoteWidgetIdsByChangedKeysAndMarksDataOnlyListUpdates() {
        val sentIntents = mutableListOf<Intent>()
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(baseContext)
        prefs.edit()
            .clear()
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 41, "key-A")
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 42, "key-B")
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 43, "key-B")
            .commit()

        val appWidgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(appWidgetManager).setAllowedToBindAppWidgets(true)
        val darkSingle = ComponentName(baseContext, NoteWidgetDark::class.java)
        val lightSingle = ComponentName(baseContext, NoteWidgetLight::class.java)
        val darkList = ComponentName(baseContext, NoteListWidgetDark::class.java)
        appWidgetManager.bindAppWidgetIdIfAllowed(41, darkSingle)
        appWidgetManager.bindAppWidgetIdIfAllowed(42, darkSingle)
        appWidgetManager.bindAppWidgetIdIfAllowed(43, lightSingle)
        appWidgetManager.bindAppWidgetIdIfAllowed(44, darkList)

        val recordingContext = object : ContextWrapper(baseContext) {
            override fun sendBroadcast(intent: Intent) {
                sentIntents.add(intent)
            }
        }

        WidgetUtils.updateNoteWidgets(
            recordingContext,
            changedNoteKeys = setOf("key-A"),
            isDataOnly = true,
        )

        assertEquals(2, sentIntents.size)

        val darkSingleIntent = sentIntents[0]
        assertEquals(darkSingle, darkSingleIntent.component)
        assertArrayEquals(intArrayOf(41), darkSingleIntent.getIntArrayExtra(NoteWidgetDark.KEY_WIDGET_IDS_DARK))

        val darkListIntent = sentIntents[1]
        assertEquals(darkList, darkListIntent.component)
        assertArrayEquals(intArrayOf(44), darkListIntent.getIntArrayExtra(NoteListWidgetDark.KEY_LIST_WIDGET_IDS_DARK))
        assertTrue(darkListIntent.getBooleanExtra(WidgetUtils.EXTRA_DATA_ONLY_UPDATE, false))
    }
}
