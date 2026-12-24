package com.automattic.simplenote

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.widget.ListView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.simperium.client.Bucket
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Picking a note in a configure activity sends the widget's first update. Its body must go through
 * [WidgetUtils.capWidgetContent] like the providers' refreshes, or a huge note overflows the binder limit at setup.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteWidgetConfigureContentCapTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val max = WidgetUtils.MAX_WIDGET_CONTENT_CHARS
    private val body = "First line\n" + "x".repeat(max * 10)
    private val note = Note("huge-note").apply { content = "Huge note\n$body" }

    @Before
    fun setUp() {
        val signedInUser = mock<User> { on { status } doReturn User.Status.AUTHORIZED }
        ScreenshotDataOverrides.simperium = mock { on { user } doReturn signedInUser }
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun search(request: NoteSearchRequest): NoteQueryResult =
                NoteQueryResult.Notes(cursorOf(note), searchSnapshot = null)
        }
    }

    @After
    fun tearDown() {
        ScreenshotDataOverrides.simperium = null
        ScreenshotDataOverrides.notesRepository = null
    }

    @Test
    fun lightConfigureSendsCappedBodyInFirstUpdate() {
        assertFirstUpdateIsCapped(NoteWidgetLightConfigureActivity::class.java, isLight = true)
    }

    @Test
    fun darkConfigureSendsCappedBodyInFirstUpdate() {
        assertFirstUpdateIsCapped(NoteWidgetDarkConfigureActivity::class.java, isLight = false)
    }

    private fun <A : Activity> assertFirstUpdateIsCapped(activityClass: Class<A>, isLight: Boolean) {
        val widgetManager = shadowOf(AppWidgetManager.getInstance(context))
        val widgetId = widgetManager.createWidget(
            AppWidgetProvider::class.java,
            PrefUtils.getLayoutWidget(context, isLight)
        )
        val intent = Intent(context, activityClass).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        val activity = Robolectric.buildActivity(activityClass, intent).create().get()
        shadowOf(Looper.getMainLooper()).idle()

        val list = ShadowDialog.getLatestDialog().findViewById<ListView>(R.id.list)
        list.adapter.getView(0, null, list).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        val sentBody = widgetManager.getViewFor(widgetId).findViewById<TextView>(R.id.widget_text_content).text
        assertEquals(max, sentBody.length)
        assertEquals(body.substring(0, max), sentBody.toString())
    }

    private fun cursorOf(note: Note): Bucket.ObjectCursor<Note> = mock {
        on { count } doReturn 1
        on { moveToPosition(any()) } doReturn true
        on { getColumnIndexOrThrow(anyOrNull()) } doReturn 0
        on { getObject() } doReturn note
    }
}
