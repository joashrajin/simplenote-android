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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WidgetUtilsBroadcastTest {
    @Test
    fun updateNoteWidgetsSendsExplicitComponentBroadcastsForAllFourProviders() {
        val sentIntents = mutableListOf<Intent>()
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val recordingContext = object : ContextWrapper(baseContext) {
            override fun sendBroadcast(intent: Intent) {
                sentIntents.add(intent)
            }
        }

        WidgetUtils.updateNoteWidgets(recordingContext)

        assertEquals(4, sentIntents.size)

        val expected = listOf(
            NoteWidgetDark::class.java to NoteWidgetDark.KEY_WIDGET_IDS_DARK,
            NoteWidgetLight::class.java to NoteWidgetLight.KEY_WIDGET_IDS_LIGHT,
            NoteListWidgetDark::class.java to NoteListWidgetDark.KEY_LIST_WIDGET_IDS_DARK,
            NoteListWidgetLight::class.java to NoteListWidgetLight.KEY_LIST_WIDGET_IDS_LIGHT,
        )

        expected.forEachIndexed { index, (providerClass, idsKey) ->
            val intent = sentIntents[index]
            assertEquals(AppWidgetManager.ACTION_APPWIDGET_UPDATE, intent.action)
            assertEquals(ComponentName(recordingContext, providerClass), intent.component)
            assertArrayEquals(intArrayOf(), intent.getIntArrayExtra(idsKey))
        }
    }
}
