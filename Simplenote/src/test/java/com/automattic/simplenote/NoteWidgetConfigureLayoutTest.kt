package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Picking a note in a configure activity sends the widget a full layout. Since the widgets became
 * reconfigurable, that widget may already be wide, so the layout must follow its width as an update
 * does: title and body above 200dp, title alone otherwise. The activities are only constructed: the
 * fields onCreate fills for a signed-in user are set directly, so no Simperium session is needed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteWidgetConfigureLayoutTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun lightWidgetReconfiguredWideShowsTitleAndBody() {
        val widget = widgetAfterPicking(NoteWidgetLightConfigureActivity::class.java, R.layout.note_widget_light, 300) {
            showNoteOnWidget(note())
        }

        assertWideLayout(widget)
    }

    @Test
    fun darkWidgetReconfiguredWideShowsTitleAndBody() {
        val widget = widgetAfterPicking(NoteWidgetDarkConfigureActivity::class.java, R.layout.note_widget_dark, 300) {
            showNoteOnWidget(note())
        }

        assertWideLayout(widget)
    }

    @Test
    fun lightWidgetConfiguredNarrowShowsTitleOnly() {
        val widget = widgetAfterPicking(NoteWidgetLightConfigureActivity::class.java, R.layout.note_widget_light, 200) {
            showNoteOnWidget(note())
        }

        assertNarrowLayout(widget)
    }

    @Test
    fun darkWidgetConfiguredNarrowShowsTitleOnly() {
        val widget = widgetAfterPicking(NoteWidgetDarkConfigureActivity::class.java, R.layout.note_widget_dark, 200) {
            showNoteOnWidget(note())
        }

        assertNarrowLayout(widget)
    }

    private fun <A : Activity> widgetAfterPicking(
        activityClass: Class<A>,
        layout: Int,
        maxWidth: Int,
        pick: A.() -> Unit,
    ): View {
        val options = Bundle().apply { putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, maxWidth) }
        val widgetManager = mock<AppWidgetManager> { on { getAppWidgetOptions(WIDGET_ID) } doReturn options }
        val activity = Robolectric.buildActivity(activityClass, Intent(context, activityClass)).get()
        setField(activity, "mWidgetManager", widgetManager)
        setField(activity, "mRemoteViews", RemoteViews(context.packageName, layout))
        setField(activity, "mAppWidgetId", WIDGET_ID)

        activity.pick()

        val sent = argumentCaptor<RemoteViews>()
        verify(widgetManager).updateAppWidget(eq(WIDGET_ID), sent.capture())
        assertTrue(activity.isFinishing)
        return sent.firstValue.apply(context, FrameLayout(context))
    }

    private fun assertWideLayout(widget: View) {
        assertEquals(View.GONE, widget.findViewById<View>(R.id.widget_text).visibility)
        assertEquals(View.VISIBLE, widget.findViewById<View>(R.id.widget_text_title).visibility)
        assertEquals(View.VISIBLE, widget.findViewById<View>(R.id.widget_text_content).visibility)
        assertEquals(TITLE, widget.findViewById<TextView>(R.id.widget_text_title).text.toString())
        assertEquals(BODY, widget.findViewById<TextView>(R.id.widget_text_content).text.toString())
    }

    private fun assertNarrowLayout(widget: View) {
        assertEquals(View.VISIBLE, widget.findViewById<View>(R.id.widget_text).visibility)
        assertEquals(View.GONE, widget.findViewById<View>(R.id.widget_text_title).visibility)
        assertEquals(View.GONE, widget.findViewById<View>(R.id.widget_text_content).visibility)
        assertEquals(TITLE, widget.findViewById<TextView>(R.id.widget_text).text.toString())
    }

    private fun note(): Note = Note("widget-note").apply { content = "$TITLE\n$BODY" }

    private fun setField(target: Any, name: String, value: Any) {
        val field = generateSequence<Class<*>>(target.javaClass) { it.superclass }
            .firstNotNullOf { clazz -> runCatching { clazz.getDeclaredField(name) }.getOrNull() }
        field.isAccessible = true
        field.set(target, value)
    }

    private companion object {
        const val WIDGET_ID = 42
        const val TITLE = "Shopping"
        const val BODY = "Milk and eggs"
    }
}
