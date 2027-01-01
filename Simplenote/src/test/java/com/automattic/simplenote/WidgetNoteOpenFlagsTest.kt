package com.automattic.simplenote

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.widget.ListView
import android.widget.RemoteViews
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.utils.PrefUtils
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
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * A note opened from a widget goes on top of the running app, so its note list keeps its tag, search and scroll
 * position for Back. NoteEditorActivityNoteOpenTwiceTest covers leaving that editor past older ones below it.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class WidgetNoteOpenFlagsTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val note = Note("widget-note").apply { content = "Widget note\nBody" }
    private val onTopOfTheApp = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP

    @Before
    fun setUp() {
        val signedInUser = mock<User> { on { status } doReturn User.Status.AUTHORIZED }
        ScreenshotDataOverrides.simperium = mock { on { user } doReturn signedInUser }
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun getNote(key: String): Note = note
            override suspend fun lookUpNote(key: String): Note = note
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
    fun aTapOnTheLightNoteWidgetKeepsTheRunningApp() {
        assertEquals(onTopOfTheApp, flagsOfTheTapAfterUpdate(NoteWidgetLight()))
    }

    @Test
    fun aTapOnTheDarkNoteWidgetKeepsTheRunningApp() {
        assertEquals(onTopOfTheApp, flagsOfTheTapAfterUpdate(NoteWidgetDark()))
    }

    @Test
    fun aTapOnANewlyPlacedLightWidgetKeepsTheRunningApp() {
        assertEquals(onTopOfTheApp, flagsOfTheTapAfterSetup(NoteWidgetLightConfigureActivity::class.java))
    }

    @Test
    fun aTapOnANewlyPlacedDarkWidgetKeepsTheRunningApp() {
        assertEquals(onTopOfTheApp, flagsOfTheTapAfterSetup(NoteWidgetDarkConfigureActivity::class.java))
    }

    @Test
    fun aTapOnARowOfTheNoteListWidgetKeepsTheRunningApp() {
        val factory = NoteListWidgetFactory(context, Intent())
        factory.onDataSetChanged()

        assertEquals(onTopOfTheApp, fillInIntent(factory.getViewAt(0)).flags)
    }

    private fun flagsOfTheTapAfterUpdate(provider: AppWidgetProvider): Int {
        val widgetId = placeWidget()
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + widgetId, note.simperiumKey)
            .commit()

        // onUpdate() needs a broadcast to go async, so this runs what it does for one widget.
        ReflectionHelpers.callInstanceMethod<Unit>(
            provider,
            "updateWidget",
            ClassParameter.from(Context::class.java, context),
            ClassParameter.from(AppWidgetManager::class.java, AppWidgetManager.getInstance(context)),
            ClassParameter.from(Int::class.javaPrimitiveType, widgetId),
            ClassParameter.from(Bundle::class.java, Bundle()),
        )

        return tapFlags(widgetId)
    }

    private fun <A : Activity> flagsOfTheTapAfterSetup(activityClass: Class<A>): Int {
        val widgetId = placeWidget()
        val intent = Intent(context, activityClass).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        Robolectric.buildActivity(activityClass, intent).create()
        shadowOf(Looper.getMainLooper()).idle()

        val list = ShadowDialog.getLatestDialog().findViewById<ListView>(R.id.list)
        list.adapter.getView(0, null, list).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        return tapFlags(widgetId)
    }

    private fun placeWidget(): Int = shadowOf(AppWidgetManager.getInstance(context))
        .createWidget(AppWidgetProvider::class.java, PrefUtils.getLayoutWidget(context, true))

    private fun tapFlags(widgetId: Int): Int {
        val tap = PendingIntent.getActivity(
            context,
            widgetId,
            Intent(context, NoteEditorActivity::class.java),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )!!
        return shadowOf(tap).savedIntent.flags
    }

    // RemoteViews has no way to read back a row's fill-in intent outside a collection view.
    private fun fillInIntent(views: RemoteViews): Intent {
        val actions = field(views, "mActions") as List<*>
        return actions.filterNotNull().firstNotNullOf { action ->
            runCatching { field(field(action, "mResponse")!!, "mFillIntent") as Intent }.getOrNull()
        }
    }

    private fun field(target: Any, name: String): Any? =
        generateSequence<Class<*>>(target.javaClass) { it.superclass }
            .firstNotNullOf { type -> type.declaredFields.firstOrNull { it.name == name } }
            .apply { isAccessible = true }
            .get(target)

    private fun cursorOf(note: Note): Bucket.ObjectCursor<Note> = mock {
        on { count } doReturn 1
        on { moveToPosition(any()) } doReturn true
        on { getColumnIndex(anyOrNull()) } doReturn 0
        on { getColumnIndexOrThrow(anyOrNull()) } doReturn 0
        on { simperiumKey } doReturn note.simperiumKey
        on { getObject() } doReturn note
        on { simperiumKey } doReturn note.simperiumKey
    }
}
