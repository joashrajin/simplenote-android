package com.automattic.simplenote.utils

import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WidgetUtilsIntentsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun layoutIntentCarriesItsActionClickStatAndClearTaskFlags() {
        val intent = WidgetUtils.buildNoteListWidgetLayoutIntent(context, Stat.NOTE_LIST_WIDGET_TAPPED)

        assertEquals("${context.packageName}.action.NOTE_LIST_WIDGET_LAYOUT", intent.action)
        assertEquals(expectedComponent(), intent.component)
        assertEquals(Stat.NOTE_LIST_WIDGET_TAPPED, clickStat(intent))
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP, intent.flags)
    }

    @Test
    fun buttonIntentOmitsTheClickExtraWhenNoStatIsSupplied() {
        val intent = WidgetUtils.buildNoteListWidgetButtonIntent(context, null)

        assertEquals("${context.packageName}.action.NOTE_LIST_WIDGET_BUTTON", intent.action)
        assertEquals(expectedComponent(), intent.component)
        assertFalse(intent.hasExtra(WidgetUtils.KEY_LIST_WIDGET_CLICK))
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP, intent.flags)
    }

    @Test
    fun buttonIntentKeepsTheClickStatWhenOneIsSupplied() {
        val intent = WidgetUtils.buildNoteListWidgetButtonIntent(context, Stat.NOTE_LIST_WIDGET_BUTTON_TAPPED)

        assertEquals(Stat.NOTE_LIST_WIDGET_BUTTON_TAPPED, clickStat(intent))
    }

    @Test
    fun layoutPendingIntentUsesTheWidgetIdAsRequestCodeAndIsImmutable() {
        val pendingIntent = WidgetUtils.getNoteListWidgetLayoutPendingIntent(context, 42, Stat.NOTE_LIST_WIDGET_TAPPED)

        val shadow = shadowOf(pendingIntent)
        assertEquals(42, shadow.requestCode)
        assertEquals(PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE, shadow.flags)
        assertEquals("${context.packageName}.action.NOTE_LIST_WIDGET_LAYOUT", shadow.savedIntent.action)
        assertEquals(Stat.NOTE_LIST_WIDGET_TAPPED, clickStat(shadow.savedIntent))
    }

    @Test
    fun buttonPendingIntentCarriesTheNullClickChoice() {
        val pendingIntent = WidgetUtils.getNoteListWidgetButtonPendingIntent(context, 7, null)

        val shadow = shadowOf(pendingIntent)
        assertEquals(7, shadow.requestCode)
        assertEquals("${context.packageName}.action.NOTE_LIST_WIDGET_BUTTON", shadow.savedIntent.action)
        assertFalse(shadow.savedIntent.hasExtra(WidgetUtils.KEY_LIST_WIDGET_CLICK))
    }

    private fun expectedComponent() = ComponentName(context.packageName, IntentUtils.getMainActivityClassName(context))

    private fun clickStat(intent: Intent) = intent.getSerializableExtra(WidgetUtils.KEY_LIST_WIDGET_CLICK)
}
