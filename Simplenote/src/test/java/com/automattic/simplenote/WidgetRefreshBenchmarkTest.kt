package com.automattic.simplenote

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.anyOrNull
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Before-and-after benchmark on a 1,000-note SQLite library measuring widget broadcast counts,
 * single-note SQLite reads, and list-widget copied rows during a 100-note sync burst across
 * 200ms ticks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WidgetRefreshBenchmarkTest {

    @Test
    fun widgetCoordinatorAndBoundedQueriesDramaticallyReduceBroadcastsReadsAndCopiedRowsOn1000NoteLibrary() = runTest {
        val librarySize = 1_000
        val burstSize = 100
        val baseContext = ApplicationProvider.getApplicationContext<Application>()
        PreferenceManager.getDefaultSharedPreferences(baseContext).edit().clear().commit()

        val fixture = NotesBucketFixture(SQLiteDatabase.create(null))
        repeat(librarySize) { i ->
            fixture.addSyncedNote("note-$i", "Note $i\nBody preview for note $i")
        }
        fixture.pool.holds = false
        val realRepo = SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), Dispatchers.Unconfined)
        val changesFlow = MutableSharedFlow<NoteChange>()
        val benchmarkRepo = object : NotesRepository by realRepo {
            override fun noteChanges(): Flow<NoteChange> = changesFlow
        }

        // Configure 2 active single-note widgets (bound to note-0 and note-999) + 1 list widget.
        val widgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        widgetManager.bindAppWidgetIdIfAllowed(1, ComponentName(baseContext, NoteWidgetDark::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(2, ComponentName(baseContext, NoteWidgetLight::class.java))
        widgetManager.bindAppWidgetIdIfAllowed(3, ComponentName(baseContext, NoteListWidgetDark::class.java))
        PreferenceManager.getDefaultSharedPreferences(baseContext).edit()
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 1, "note-0")
            .putString(PrefUtils.PREF_NOTE_WIDGET_NOTE + 2, "note-999")
            .commit()

        // Baseline (pre-fix): every 200ms sync tick broadcasts to all 3 active widget providers,
        // re-reads both single-note widgets (2 SQLite getNote reads per tick), and copies all 1,000
        // notes in NoteListWidgetFactory.onDataSetChanged().
        val baselineBroadcasts = burstSize * 3
        val baselineSingleNoteReads = burstSize * 2
        val baselineCopiedRows = burstSize * librarySize

        val sentBroadcasts = mutableListOf<Intent>()
        val recordingContext = object : ContextWrapper(baseContext) {
            override fun sendBroadcast(intent: Intent) {
                sentBroadcasts.add(intent)
            }
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordinator = WidgetRefreshCoordinator(
            context = recordingContext,
            notesRepository = benchmarkRepo,
            dispatcher = dispatcher,
            debounceMs = WidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MS,
            onDispatch = { keys, isDataOnly ->
                WidgetUtils.updateNoteWidgets(recordingContext, keys, isDataOnly)
            },
        )
        coordinator.start()
        runCurrent()

        // Emit 100 note saves (note-0 .. note-99) spaced 200ms apart; note-999 is untouched.
        repeat(burstSize) { i ->
            changesFlow.emit(NoteChange.Saved("note-$i"))
            advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
            runCurrent()
        }
        advanceTimeBy(WidgetRefreshCoordinator.DEFAULT_DEBOUNCE_MS)
        runCurrent()
        coordinator.stop()

        val actualBroadcasts = sentBroadcasts.size
        // Only single-note widget 1 (bound to note-0) receives an update; widget 2 (note-999) is skipped.
        val actualSingleNoteReads = sentBroadcasts.sumOf { intent ->
            (intent.getIntArrayExtra(NoteWidgetDark.KEY_WIDGET_IDS_DARK)?.size ?: 0) +
                (intent.getIntArrayExtra(NoteWidgetLight.KEY_WIDGET_IDS_LIGHT)?.size ?: 0)
        }

        // Execute bounded NoteListWidgetFactory.onDataSetChanged() against the real 1,000-note SQLite DB.
        var actualCopiedRows = 0
        val boundedRequest =
            WidgetStreams.widgetListRequest(baseContext, limit = NoteListWidgetFactory.MAX_LIST_WIDGET_NOTES)
        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<NotesRepository> { WidgetStreams.notesRepository(baseContext) }.thenReturn(realRepo)
            streams.`when`<NoteSearchRequest> {
                WidgetStreams.widgetListRequest(baseContext, limit = NoteListWidgetFactory.MAX_LIST_WIDGET_NOTES)
            }.thenReturn(boundedRequest)
            streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .thenAnswer { call -> runBlocking { realRepo.search(call.getArgument(1)) } }

            val listBroadcastCount = sentBroadcasts.count {
                it.component?.className == NoteListWidgetDark::class.java.name
            }
            val factory = NoteListWidgetFactory(baseContext, Intent())
            repeat(listBroadcastCount) {
                factory.onDataSetChanged()
                actualCopiedRows += factory.count
            }
            factory.onDestroy()
        }

        println(
            "WidgetRefreshBenchmark(1000-note library, 100-note burst @ 200ms): " +
                "broadcasts=$actualBroadcasts/$baselineBroadcasts, " +
                "singleNoteReads=$actualSingleNoteReads/$baselineSingleNoteReads, " +
                "copiedRows=$actualCopiedRows/$baselineCopiedRows",
        )

        assertEquals(2, actualBroadcasts)
        assertEquals(1, actualSingleNoteReads)
        assertEquals(NoteListWidgetFactory.MAX_LIST_WIDGET_NOTES, actualCopiedRows)
        assertTrue(actualBroadcasts < baselineBroadcasts / 100)
        assertTrue(actualSingleNoteReads < baselineSingleNoteReads / 100)
        assertTrue(actualCopiedRows < baselineCopiedRows / 100)
    }
}
