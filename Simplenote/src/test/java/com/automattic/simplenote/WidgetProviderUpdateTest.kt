package com.automattic.simplenote

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.utils.WidgetUtils.KEY_LIST_WIDGET_CLICK
import com.automattic.simplenote.utils.WidgetUtils.KEY_WIDGET_CLICK
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.User
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.kotlin.wheneverBlocking
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPendingIntent

/** What each widget provider puts on the home screen: the light or dark values, and where its taps lead. */
@RunWith(RobolectricTestRunner::class)
@Config(application = NoteListWidgetDarkTest.WidgetTestApplication::class, sdk = [35])
class WidgetProviderUpdateTest {
    private lateinit var app: NoteListWidgetDarkTest.WidgetTestApplication
    private val appWidgetManager: AppWidgetManager = mock {
        on { getAppWidgetOptions(any()) } doReturn Bundle()
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.reset()
        PreferenceManager.getDefaultSharedPreferences(app).edit().clear().commit()
        // AppWidgetManager.getInstance returns null on a device without widgets.
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_APP_WIDGETS, true)
    }

    @Test
    fun darkWidgetSignedOut() = assertSignedOut(NoteWidgetDark(), R.color.text_title_dark)

    @Test
    fun lightWidgetSignedOut() = assertSignedOut(NoteWidgetLight(), R.color.text_title_light)

    @Test
    fun darkWidgetWithItsNote() = assertShowsNote(NoteWidgetDark(), R.color.text_title_dark)

    @Test
    fun lightWidgetWithItsNote() = assertShowsNote(NoteWidgetLight(), R.color.text_title_light)

    @Test
    fun darkWidgetWithAMissingNoteOpensTheDarkPicker() = assertMissingNote(
        NoteWidgetDark(),
        NoteWidgetDarkConfigureActivity::class.java,
        R.color.text_title_dark,
    )

    @Test
    fun lightWidgetWithAMissingNoteOpensTheLightPicker() = assertMissingNote(
        NoteWidgetLight(),
        NoteWidgetLightConfigureActivity::class.java,
        R.color.text_title_light,
    )

    // Every update of a widget whose note was deleted would otherwise read every note.
    @Test
    fun aWidgetWhoseNoteIsGoneDoesNotReadEveryNote() {
        chooseNote("gone")
        val noNotes: Bucket.ObjectCursor<Note> = mock()
        val bucket: Bucket<Note> = mock {
            on { get("gone") } doAnswer { throw BucketObjectMissingException() }
            on { allObjects() } doReturn noNotes
        }
        app.notesRepository = SimperiumNotesRepository(bucket, SearchQueryBuilder(), Dispatchers.Unconfined)

        val root = update(NoteWidgetDark())

        assertTitle(root, app.getString(R.string.note_not_found), R.color.text_title_dark)
        verify(bucket, never()).allObjects()
    }

    @Test
    fun darkWidgetWithATrashedNoteOpensTheDarkPicker() = assertTrashedNote(
        NoteWidgetDark(),
        NoteWidgetDarkConfigureActivity::class.java,
        R.color.text_title_dark,
    )

    @Test
    fun lightWidgetWithATrashedNoteOpensTheLightPicker() = assertTrashedNote(
        NoteWidgetLight(),
        NoteWidgetLightConfigureActivity::class.java,
        R.color.text_title_light,
    )

    @Test
    fun darkWidgetWithNoChosenNoteOpensTheDarkPicker() = assertNoChosenNote(
        NoteWidgetDark(),
        NoteWidgetDarkConfigureActivity::class.java,
        R.color.text_title_dark,
    )

    @Test
    fun lightWidgetWithNoChosenNoteOpensTheLightPicker() = assertNoChosenNote(
        NoteWidgetLight(),
        NoteWidgetLightConfigureActivity::class.java,
        R.color.text_title_light,
    )

    @Test
    fun deletingWidgetRemovesOnlyItsNotePreference() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(app)
        prefs.edit()
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + WIDGET_ID, "deleted-key")
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 99, "kept-key")
            .commit()

        NoteWidgetDark().onDeleted(app, intArrayOf(WIDGET_ID))

        assertFalse(prefs.contains(PrefUtils.PREF_NOTE_WIDGET_NOTE + WIDGET_ID))
        assertEquals("kept-key", prefs.getString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 99, null))
    }

    @Test
    fun darkWidgetUpdatesOnItsOwnIdsBroadcast() =
        assertUpdatesOnIdsBroadcast(NoteWidgetDark(), "key_widget_ids_dark")

    @Test
    fun lightWidgetUpdatesOnItsOwnIdsBroadcast() =
        assertUpdatesOnIdsBroadcast(NoteWidgetLight(), "key_widget_ids_light")

    @Test
    fun darkListWidgetSignedIn() = assertListSignedIn(
        NoteListWidgetDark(),
        NoteListWidgetDarkService::class.java,
        isLight = false,
        titleColor = R.color.text_title_dark,
    )

    @Test
    fun lightListWidgetSignedIn() = assertListSignedIn(
        NoteListWidgetLight(),
        NoteListWidgetLightService::class.java,
        isLight = true,
        titleColor = R.color.text_title_light,
    )

    // The provider asks the database for a note, which can wait for a list being read.
    @Test
    fun aListWidgetIsUpdatedOffTheMainThread() {
        val (spied, pendingResult) = spyWithPendingResult(NoteListWidgetDark())
        val threads = mutableListOf<Thread>()
        doAnswer { threads.add(Thread.currentThread()) }.whenever(appWidgetManager)
            .updateAppWidget(eq(WIDGET_ID), any<RemoteViews>())

        spied.onUpdate(app, appWidgetManager, intArrayOf(WIDGET_ID))

        verify(pendingResult, timeout(TIMEOUT_MS)).finish()
        assertEquals(1, threads.size)
        assertNotEquals(Thread.currentThread(), threads.single())
    }

    @Test
    fun darkListWidgetUpdatesOnItsOwnIdsBroadcast() =
        assertUpdatesOnIdsBroadcast(NoteListWidgetDark(), "key_list_widget_ids_dark")

    @Test
    fun lightListWidgetUpdatesOnItsOwnIdsBroadcast() =
        assertUpdatesOnIdsBroadcast(NoteListWidgetLight(), "key_list_widget_ids_light")

    private fun assertSignedOut(provider: AppWidgetProvider, titleColor: Int) {
        app.userStatus = User.Status.NOT_AUTHORIZED

        val root = update(provider)

        assertTitle(root, app.getString(R.string.log_in_use_widget), titleColor)
        val click = activityIntent(IntentUtils.maybeAliasedIntent(app))
        assertEquals(Stat.NOTE_WIDGET_SIGN_IN_TAPPED, click.extras!!.get(KEY_WIDGET_CLICK))
    }

    private fun assertShowsNote(provider: AppWidgetProvider, titleColor: Int) {
        chooseNote("note-key")
        val note: Note = mock {
            on { simperiumKey } doReturn "note-key"
            on { title } doReturn "Shopping"
            on { contentAfterTitleLine } doReturn "\nMilk"
            on { isMarkdownEnabled } doReturn true
            on { isPreviewEnabled } doReturn false
        }
        wheneverBlocking { app.notesRepository.lookUpNote("note-key") }.thenReturn(note)

        val root = update(provider)

        assertTitle(root, "Shopping", titleColor)
        assertEquals("Milk", root.findViewById<TextView>(R.id.widget_text_content).text.toString())
        val click = activityIntent(Intent(app, NoteEditorActivity::class.java))
        assertEquals("note-key", click.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertTrue(click.getBooleanExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, false))
        assertTrue(click.getBooleanExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, false))
        assertFalse(click.getBooleanExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, true))
        assertEquals(Stat.NOTE_WIDGET_NOTE_TAPPED, click.extras!!.get(KEY_WIDGET_CLICK))
    }

    private fun assertMissingNote(provider: AppWidgetProvider, picker: Class<*>, titleColor: Int) {
        chooseNote("gone")
        wheneverBlocking { app.notesRepository.lookUpNote("gone") }.thenReturn(null)

        val root = update(provider)

        assertTitle(root, app.getString(R.string.note_not_found), titleColor)
        val click = activityIntent(Intent(app, picker))
        assertEquals(WIDGET_ID, click.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        assertEquals(Stat.NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED, click.extras!!.get(KEY_WIDGET_CLICK))
    }

    private fun assertTrashedNote(provider: AppWidgetProvider, picker: Class<*>, titleColor: Int) {
        chooseNote("trashed-key")
        val trashedNote: Note = mock {
            on { simperiumKey } doReturn "trashed-key"
            on { title } doReturn "Secret"
            on { contentAfterTitleLine } doReturn "\nBody"
            on { isDeleted } doReturn true
        }
        wheneverBlocking { app.notesRepository.lookUpNote("trashed-key") }.thenReturn(trashedNote)
        val wideOptions = Bundle().apply { putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 300) }
        whenever(appWidgetManager.getAppWidgetOptions(WIDGET_ID)).thenReturn(wideOptions)

        val root = update(provider)

        assertTitle(root, app.getString(R.string.note_widget_in_trash), titleColor)
        val subtitle = root.findViewById<TextView>(R.id.widget_text_content)
        assertEquals(View.VISIBLE, subtitle.visibility)
        assertEquals(app.getString(R.string.note_widget_tap_to_select), subtitle.text.toString())
        val click = activityIntent(Intent(app, picker))
        assertEquals(WIDGET_ID, click.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        assertEquals(Stat.NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED, click.extras!!.get(KEY_WIDGET_CLICK))
    }

    private fun assertNoChosenNote(provider: AppWidgetProvider, picker: Class<*>, titleColor: Int) {
        val root = update(provider)

        assertTitle(root, app.getString(R.string.note_not_found), titleColor)
        val click = activityIntent(Intent(app, picker))
        assertEquals(WIDGET_ID, click.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        assertEquals(Stat.NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED, click.extras!!.get(KEY_WIDGET_CLICK))
    }

    private fun assertUpdatesOnIdsBroadcast(provider: AppWidgetProvider, extraKey: String) {
        val spied = spy(provider)
        doNothing().whenever(spied).onUpdate(any(), any(), any())

        spied.onReceive(app, Intent().putExtra(extraKey, intArrayOf(WIDGET_ID)))

        val ids = argumentCaptor<IntArray>()
        verify(spied).onUpdate(eq(app), any(), ids.capture())
        assertEquals(listOf(WIDGET_ID), ids.firstValue.toList())
    }

    private fun assertListSignedIn(
        provider: AppWidgetProvider,
        service: Class<*>,
        isLight: Boolean,
        titleColor: Int,
    ) {
        provider.onUpdate(app, appWidgetManager, intArrayOf(WIDGET_ID))

        val views = capturedViews()
        assertEquals(PrefUtils.getLayoutWidgetList(app, isLight), views.layoutId)
        val root = views.apply(app, FrameLayout(app))
        assertEquals(color(titleColor), root.findViewById<TextView>(R.id.widget_text).currentTextColor)

        val serviceIntent = remoteAdapterIntent(views)
        assertEquals(service.name, serviceIntent.component!!.className)
        assertEquals(isLight, serviceIntent.getBooleanExtra(NoteListWidgetFactory.EXTRA_IS_LIGHT, !isLight))
        assertEquals(WIDGET_ID, serviceIntent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))

        val template = existing(Intent(app, NoteEditorActivity::class.java), PendingIntent.FLAG_MUTABLE)
        assertEquals(PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE, template.flags)
        assertEquals(WIDGET_ID, template.requestCode)

        val layoutClick = existing(WidgetUtils.buildNoteListWidgetLayoutIntent(app, Stat.NOTE_LIST_WIDGET_TAPPED))
        assertEquals(WIDGET_ID, layoutClick.requestCode)
        assertEquals(Stat.NOTE_LIST_WIDGET_TAPPED, layoutClick.savedIntent.extras!!.get(KEY_LIST_WIDGET_CLICK))
    }

    // The launcher starts the adapter's service, so nothing but the action itself shows which one was set.
    private fun remoteAdapterIntent(views: RemoteViews): Intent {
        val actions = RemoteViews::class.java.getDeclaredField("mActions").apply { isAccessible = true }
        return (actions.get(views) as List<*>).firstNotNullOf { action ->
            action!!.javaClass.declaredFields
                .firstOrNull { it.type == Intent::class.java }
                ?.apply { isAccessible = true }
                ?.get(action) as Intent?
        }
    }

    private fun spyWithPendingResult(
        provider: AppWidgetProvider,
    ): Pair<AppWidgetProvider, BroadcastReceiver.PendingResult> {
        val pendingResult: BroadcastReceiver.PendingResult = mock()
        val spied = spy(provider)
        doReturn(pendingResult).whenever(spied).goAsync()
        return spied to pendingResult
    }

    private fun update(provider: AppWidgetProvider): View {
        val (spied, pendingResult) = spyWithPendingResult(provider)
        spied.onUpdate(app, appWidgetManager, intArrayOf(WIDGET_ID))
        verify(pendingResult, timeout(TIMEOUT_MS)).finish()
        val views = capturedViews()
        assertEquals(PrefUtils.getLayoutWidget(app, isLightProvider(provider)), views.layoutId)
        return views.apply(app, FrameLayout(app))
    }

    private fun isLightProvider(provider: AppWidgetProvider) = provider is NoteWidgetLight

    private fun capturedViews(): RemoteViews {
        val views = argumentCaptor<RemoteViews>()
        verify(appWidgetManager).updateAppWidget(eq(WIDGET_ID), views.capture())
        return views.firstValue
    }

    private fun chooseNote(key: String) {
        PreferenceManager.getDefaultSharedPreferences(app).edit()
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + WIDGET_ID, key)
            .commit()
    }

    private fun assertTitle(root: View, title: String, titleColor: Int) {
        listOf(R.id.widget_text, R.id.widget_text_title).forEach { id ->
            val view = root.findViewById<TextView>(id)
            assertEquals(title, view.text.toString())
            assertEquals(color(titleColor), view.currentTextColor)
        }
    }

    private fun color(id: Int) = ContextCompat.getColor(app, id)

    private fun existing(intent: Intent, mutability: Int = PendingIntent.FLAG_IMMUTABLE): ShadowPendingIntent {
        val flags = PendingIntent.FLAG_NO_CREATE or mutability
        return shadowOf(PendingIntent.getActivity(app, WIDGET_ID, intent, flags)!!)
    }

    private fun activityIntent(intent: Intent): Intent {
        val pendingIntent = existing(intent)
        assertEquals(WIDGET_ID, pendingIntent.requestCode)
        assertTrue(pendingIntent.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        return pendingIntent.savedIntent
    }

    private companion object {
        const val WIDGET_ID = 7
        const val TIMEOUT_MS = 5_000L
    }
}
