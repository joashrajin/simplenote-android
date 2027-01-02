package com.automattic.simplenote

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.simperium.client.Bucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WidgetRefreshCoordinatorTest {
    private lateinit var baseContext: Application
    private lateinit var recordingContext: Context
    private val sentBroadcasts = mutableListOf<Intent>()
    private lateinit var repository: FakeNotesRepository

    @Before
    fun setUp() {
        baseContext = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(baseContext).edit().clear().commit()
        sentBroadcasts.clear()
        recordingContext = object : ContextWrapper(baseContext) {
            override fun sendBroadcast(intent: Intent) {
                sentBroadcasts.add(intent)
            }
        }
        repository = FakeNotesRepository()
    }

    @Test
    fun burstOf100SavedEventsAcross200msTicksProducesAtMostOneCoalescedBroadcastPerActiveProvider() = runTest {
        val widgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        widgetManager.bindAppWidgetIdIfAllowed(101, ComponentName(baseContext, NoteWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(102, ComponentName(baseContext, NoteListWidgetDark::class.java))
        PreferenceManager.getDefaultSharedPreferences(baseContext)
            .edit()
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 101, "note-42")
            .commit()

        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordinator = WidgetRefreshCoordinator(
            context = recordingContext,
            notesRepository = repository,
            dispatcher = dispatcher,
            debounceMs = WidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MS,
            onDispatch = { keys, isDataOnly ->
                WidgetUtils.updateNoteWidgets(recordingContext, keys, isDataOnly)
            },
        )
        coordinator.start()
        runCurrent()

        repeat(100) { index ->
            repository.changes.emit(NoteChange.Saved("note-$index"))
            advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
            runCurrent()
        }

        // Still inside the trailing debounce window after the final event: zero broadcasts yet.
        assertTrue(sentBroadcasts.isEmpty())

        advanceTimeBy(WidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MS)
        runCurrent()

        // Exactly one coalesced broadcast per active provider (1 single-note + 1 list).
        assertEquals(2, sentBroadcasts.size)
        val singleIntent = sentBroadcasts.single { it.component?.className == NoteWidgetDark::class.java.name }
        assertArrayEquals(intArrayOf(101), singleIntent.getIntArrayExtra(NoteWidgetDark.KEY_WIDGET_IDS_DARK))

        val listIntent = sentBroadcasts.single { it.component?.className == NoteListWidgetDark::class.java.name }
        assertArrayEquals(intArrayOf(102), listIntent.getIntArrayExtra(NoteListWidgetDark.KEY_LIST_WIDGET_IDS_DARK))
        assertTrue(listIntent.getBooleanExtra(WidgetUtils.EXTRA_DATA_ONLY_UPDATE, false))

        coordinator.stop()
    }

    @Test
    fun changingKeyAUpdatesOnlySingleNoteWidgetsBoundToKeyAAndSkipsKeyB() = runTest {
        val widgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        widgetManager.bindAppWidgetIdIfAllowed(201, ComponentName(baseContext, NoteWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(202, ComponentName(baseContext, NoteWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(203, ComponentName(baseContext, NoteWidgetLight::class.java))
        PreferenceManager.getDefaultSharedPreferences(baseContext)
            .edit()
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 201, "key-A")
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 202, "key-B")
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 203, "key-B")
            .commit()

        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordinator = WidgetRefreshCoordinator(
            context = recordingContext,
            notesRepository = repository,
            dispatcher = dispatcher,
            debounceMs = WidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MS,
            onDispatch = { keys, isDataOnly ->
                WidgetUtils.updateNoteWidgets(recordingContext, keys, isDataOnly)
            },
        )
        coordinator.start()
        runCurrent()

        repository.changes.emit(NoteChange.Saved("key-A"))
        advanceTimeBy(WidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MS)
        runCurrent()

        assertEquals(1, sentBroadcasts.size)
        val intent = sentBroadcasts.single()
        assertEquals(ComponentName(recordingContext, NoteWidgetDark::class.java), intent.component)
        assertArrayEquals(intArrayOf(201), intent.getIntArrayExtra(NoteWidgetDark.KEY_WIDGET_IDS_DARK))

        coordinator.stop()
    }

    @Test
    fun indexNetworkChangeFlushesWildcardUpdateToAllActiveWidgets() = runTest {
        val widgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        widgetManager.bindAppWidgetIdIfAllowed(301, ComponentName(baseContext, NoteWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(302, ComponentName(baseContext, NoteListWidgetLight::class.java))
        PreferenceManager.getDefaultSharedPreferences(baseContext)
            .edit()
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 301, "key-unmentioned")
            .commit()

        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordinator = WidgetRefreshCoordinator(
            context = recordingContext,
            notesRepository = repository,
            dispatcher = dispatcher,
            debounceMs = WidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MS,
            onDispatch = { keys, isDataOnly ->
                WidgetUtils.updateNoteWidgets(recordingContext, keys, isDataOnly)
            },
        )
        coordinator.start()
        runCurrent()

        repository.changes.emit(NoteChange.NetworkChanged(Bucket.ChangeType.INDEX, null))
        advanceTimeBy(WidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MS)
        runCurrent()

        assertEquals(2, sentBroadcasts.size)
        val listIntent = sentBroadcasts.single { it.component?.className == NoteListWidgetLight::class.java.name }
        assertFalse(listIntent.getBooleanExtra(WidgetUtils.EXTRA_DATA_ONLY_UPDATE, false))

        coordinator.stop()
    }

    @Test
    fun widgetPreferenceChangesFlushImmediateWildcardUpdatesToAllActiveWidgets() = runTest {
        val widgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        widgetManager.bindAppWidgetIdIfAllowed(401, ComponentName(baseContext, NoteWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(402, ComponentName(baseContext, NoteListWidgetDark::class.java))
        PreferenceManager.getDefaultSharedPreferences(baseContext)
            .edit()
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 401, "key-X")
            .commit()

        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordinator = WidgetRefreshCoordinator(
            context = recordingContext,
            notesRepository = repository,
            dispatcher = dispatcher,
            debounceMs = WidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MS,
            onDispatch = { keys, isDataOnly ->
                WidgetUtils.updateNoteWidgets(recordingContext, keys, isDataOnly)
            },
        )
        coordinator.start()
        runCurrent()

        val prefs = PreferenceManager.getDefaultSharedPreferences(baseContext)
        val watchedChanges = listOf<() -> Unit>(
            { prefs.edit().putString(PrefUtils.PREF_SORT_ORDER, "2").commit() },
            { prefs.edit().putBoolean(PrefUtils.PREF_CONDENSED_LIST, true).commit() },
            { prefs.edit().putString(PrefUtils.PREF_THEME, "1").commit() },
            { prefs.edit().putInt(PrefUtils.PREF_STYLE_INDEX, 2).commit() },
        )

        watchedChanges.forEach { triggerChange ->
            sentBroadcasts.clear()
            triggerChange()
            assertEquals("Expected immediate wildcard broadcasts to both active providers", 2, sentBroadcasts.size)
            val listIntent = sentBroadcasts.single { it.component?.className == NoteListWidgetDark::class.java.name }
            assertFalse(listIntent.getBooleanExtra(WidgetUtils.EXTRA_DATA_ONLY_UPDATE, false))
        }

        // Unrelated preferences do not trigger widget updates.
        sentBroadcasts.clear()
        prefs.edit().putBoolean(PrefUtils.PREF_MARKDOWN_ENABLED, true).commit()
        assertTrue(sentBroadcasts.isEmpty())

        // After stop(), preference changes and note changes no longer trigger broadcasts.
        coordinator.stop()
        prefs.edit().putBoolean(PrefUtils.PREF_CONDENSED_LIST, false).commit()
        repository.changes.emit(NoteChange.Saved("key-X"))
        advanceTimeBy(WidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MS * 2)
        runCurrent()
        assertTrue(sentBroadcasts.isEmpty())
    }

    @Test
    fun authUtilsLogOutSourcePreservesImmediateWildcardUpdate() {
        val widgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        widgetManager.bindAppWidgetIdIfAllowed(501, ComponentName(baseContext, NoteWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(502, ComponentName(baseContext, NoteListWidgetDark::class.java))

        WidgetUtils.updateNoteWidgets(recordingContext)

        assertEquals(2, sentBroadcasts.size)
        val listIntent = sentBroadcasts.single { it.component?.className == NoteListWidgetDark::class.java.name }
        assertFalse(listIntent.getBooleanExtra(WidgetUtils.EXTRA_DATA_ONLY_UPDATE, false))
        // Sanity check that AuthUtils class is present and exposes logOut(Context).
        assertEquals(
            "logOut",
            AuthUtils::class.java.getMethod("logOut", Context::class.java).name,
        )
    }

    private class FakeNotesRepository : NotesRepository {
        val changes = MutableSharedFlow<NoteChange>()
        override fun noteChanges(): Flow<NoteChange> = changes
        override suspend fun search(request: NoteSearchRequest): NoteQueryResult = error("unused")
        override suspend fun getNote(key: String): Note? = error("unused")
        override suspend fun trashedNoteCount(): Int = error("unused")
        override suspend fun interlinkSuggestions(
            titleFilter: String,
            sort: SortOrder,
            excludeNoteKey: String?,
        ): NoteQueryResult = error("unused")
        override suspend fun referencesTo(key: String): List<NoteReference> = error("unused")
        override suspend fun hasUnsyncedNotes(): Boolean = error("unused")
        override suspend fun allNotesForExport(): List<Note> = error("unused")
        override suspend fun createNote(content: String, key: String?): Note = error("unused")
        override suspend fun saveNote(note: Note) = error("unused")
        override fun noteForImport(content: String): Note = error("unused")
        override fun noteForImport(exportedJson: JSONObject): Note = error("unused")
        override fun saveImportedNote(note: Note) = error("unused")
        override suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note> = error("unused")
        override suspend fun emptyTrash() = error("unused")
        override suspend fun setPinned(keys: List<String>, pinned: Boolean): List<Note> = error("unused")
        override suspend fun permanentlyDelete(key: String) = error("unused")
        override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? = error("unused")
        override suspend fun setPublished(key: String, published: Boolean): Note? = error("unused")
        override suspend fun getRevisions(key: String, max: Int): RevisionsResult = error("unused")
    }
}
