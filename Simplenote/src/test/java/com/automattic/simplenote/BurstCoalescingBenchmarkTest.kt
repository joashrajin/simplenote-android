package com.automattic.simplenote

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.usecases.GetTagsUseCase
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.viewmodels.TagsViewModel
import com.simperium.client.Bucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Before-and-after benchmark comparing uncoalesced/unguarded burst dispatch against the coalesced
 * and guarded production collectors ([NotesActivityStreams], [NoteEditorStreams], [WidgetUtils],
 * and [TagsViewModel]) for 100 synthetic note changes and 50 tag changes.
 *
 * Fails if debouncing or open-note/widget guards are reverted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class BurstCoalescingBenchmarkTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    @Test
    fun noteAndTagBurstsAchieveAtLeast90PercentReductionInReloadsReadsAndWidgetBroadcasts() = runTest {
        val noteBurstSize = 100
        val tagBurstSize = 50
        val openKey = "note-0"

        // Baseline (pre-fix): every note event triggers a list reload, 4 widget broadcasts, and a
        // getNote() read in both NotesActivityStreams and NoteEditorStreams; every tag event triggers
        // allTags().
        val baselineListReloads = noteBurstSize
        val baselineActivityGetNoteReads = noteBurstSize
        val baselineEditorGetNoteReads = noteBurstSize
        val baselineWidgetBroadcasts = noteBurstSize * 4
        val baselineTagReloads = tagBurstSize

        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val sentWidgetBroadcasts = mutableListOf<Intent>()
        val recordingContext = object : ContextWrapper(baseContext) {
            override fun sendBroadcast(intent: Intent) {
                sentWidgetBroadcasts.add(intent)
            }
        }

        // Benchmark NotesActivityStreams + NoteEditorStreams + WidgetUtils with 0 active widgets.
        val activityRepo = BenchmarkNotesRepository(noteBurstSize)
        val editorRepo = BenchmarkNotesRepository(noteBurstSize)
        var actualListReloads = 0

        val activityStreams = NotesActivityStreams(activityRepo, backgroundScope)
        val editorStreams = NoteEditorStreams(editorRepo, backgroundScope)

        val activityListener = object : NotesActivityStreams.Listener {
            override fun currentNoteKey(): String = openKey
            override fun onIndexingComplete() = Unit
            override fun onNotesChanged() {
                actualListReloads++
                WidgetUtils.updateNoteWidgets(recordingContext)
            }
            override fun onNoteSaved(note: Note) = Unit
        }
        val editorListener = object : NoteEditorStreams.ChangeListener {
            override fun currentNoteKey(): String = openKey
            override fun onNoteModifiedRemotely(refreshed: Note) = Unit
            override fun onNoteSaved(note: Note) = Unit
        }

        backgroundScope.launch { activityStreams.collectChanges(activityListener) }
        editorStreams.startChangeCollection(editorListener)
        runCurrent()

        val noteStartNanos = System.nanoTime()
        repeat(noteBurstSize) { i ->
            val change = NoteChange.Saved("note-$i")
            activityRepo.changes.emit(change)
            editorRepo.changes.emit(change)
            advanceTimeBy(1)
        }
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()
        val noteElapsedMicros = (System.nanoTime() - noteStartNanos) / 1_000L

        val firstBurstListReloads = actualListReloads
        val firstBurstActivityGetNoteCount = activityRepo.getNoteCount
        val emptyWidgetsBroadcastCount = sentWidgetBroadcasts.size

        // Also verify with 1 active widget provider: coalesced refresh sends only 1 broadcast.
        val widgetManager = AppWidgetManager.getInstance(baseContext)
        shadowOf(widgetManager).setAllowedToBindAppWidgets(true)
        widgetManager.bindAppWidgetIdIfAllowed(301, ComponentName(baseContext, NoteWidgetDark::class.java))
        sentWidgetBroadcasts.clear()
        repeat(noteBurstSize) { i ->
            activityRepo.changes.emit(NoteChange.Saved("note-$i"))
            advanceTimeBy(1)
        }
        advanceTimeBy(NotesActivityStreams.DEFAULT_REFRESH_DEBOUNCE_MS)
        runCurrent()
        val singleActiveWidgetBroadcastCount = sentWidgetBroadcasts.size

        // Benchmark TagsViewModel with 50 synthetic tag changes.
        val tagsRepo = BenchmarkTagsRepository()
        val collaboratorsRepo = mock<CollaboratorsRepository>()
        whenever(collaboratorsRepo.isValidCollaborator(any())).thenReturn(false)
        val tagsViewModel = TagsViewModel(tagsRepo, GetTagsUseCase(tagsRepo, collaboratorsRepo))
        tagsViewModel.startListeningTagChanges()
        runCurrent()

        val tagStartNanos = System.nanoTime()
        repeat(tagBurstSize) {
            tagsRepo.changes.emit(true)
            advanceTimeBy(1)
        }
        advanceTimeBy(TagsViewModel.TAG_CHANGES_DEBOUNCE_MS)
        runCurrent()
        val tagElapsedMicros = (System.nanoTime() - tagStartNanos) / 1_000L
        tagsViewModel.stopListeningTagChanges()

        val listReloadReduction = 1.0 - (firstBurstListReloads.toDouble() / baselineListReloads)
        val activityReadReduction = 1.0 - (firstBurstActivityGetNoteCount.toDouble() / baselineActivityGetNoteReads)
        val editorReadReduction = 1.0 - (editorRepo.getNoteCount.toDouble() / baselineEditorGetNoteReads)
        val emptyWidgetReduction = 1.0 - (emptyWidgetsBroadcastCount.toDouble() / baselineWidgetBroadcasts)
        val activeWidgetReduction = 1.0 - (singleActiveWidgetBroadcastCount.toDouble() / baselineWidgetBroadcasts)
        val tagReloadReduction = 1.0 - (tagsRepo.allTagsCount.toDouble() / baselineTagReloads)

        println(
            "BurstCoalescingBenchmark: notes=${noteBurstSize} (${noteElapsedMicros}us) " +
                "listReloads=$firstBurstListReloads/$baselineListReloads, " +
                "activityGetNote=$firstBurstActivityGetNoteCount/$baselineActivityGetNoteReads, " +
                "editorGetNote=${editorRepo.getNoteCount}/$baselineEditorGetNoteReads, " +
                "widgetBroadcasts(none)=$emptyWidgetsBroadcastCount/$baselineWidgetBroadcasts, " +
                "widgetBroadcasts(1-active)=$singleActiveWidgetBroadcastCount/$baselineWidgetBroadcasts; " +
                "tags=${tagBurstSize} (${tagElapsedMicros}us) " +
                "allTags=${tagsRepo.allTagsCount}/$baselineTagReloads"
        )

        assertTrue("Expected >=90% list reload reduction, got $listReloadReduction", listReloadReduction >= 0.90)
        assertTrue("Expected >=90% activity getNote reduction, got $activityReadReduction", activityReadReduction >= 0.90)
        assertTrue("Expected >=90% editor getNote reduction, got $editorReadReduction", editorReadReduction >= 0.90)
        assertTrue("Expected >=90% empty widget broadcast reduction, got $emptyWidgetReduction", emptyWidgetReduction >= 0.90)
        assertTrue("Expected >=90% active widget broadcast reduction, got $activeWidgetReduction", activeWidgetReduction >= 0.90)
        assertTrue("Expected >=90% tag reload reduction, got $tagReloadReduction", tagReloadReduction >= 0.90)
    }

    private class BenchmarkNotesRepository(count: Int) : NotesRepository {
        val changes = MutableSharedFlow<NoteChange>()
        val notes = (0 until count).associate { i -> "note-$i" to Note("note-$i") }
        var getNoteCount = 0

        override fun noteChanges(): Flow<NoteChange> = changes

        override suspend fun getNote(key: String): Note? {
            getNoteCount++
            return notes[key]
        }

        override suspend fun search(request: NoteSearchRequest): NoteQueryResult = error("unused")
        override suspend fun trashedNoteCount(): Int = error("unused")
        override suspend fun interlinkSuggestions(titleFilter: String, sort: SortOrder): NoteQueryResult = error("unused")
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

    private class BenchmarkTagsRepository : TagsRepository {
        val changes = MutableSharedFlow<Boolean>()
        var allTagsCount = 0

        override suspend fun tagsChanged(): Flow<Boolean> = changes
        override suspend fun allTags(): List<TagItem> {
            allTagsCount++
            return listOf(TagItem(Tag("work"), 5))
        }

        override fun saveTag(tagName: String): Boolean = error("unused")
        override fun isTagValid(tagName: String): Boolean = error("unused")
        override fun isTagMissing(tagName: String): Boolean = error("unused")
        override fun isTagConflict(tagName: String, oldTagName: String): Boolean = error("unused")
        override fun getCanonicalTagName(tagName: String): String = error("unused")
        override suspend fun renameTag(tagName: String, oldTag: Tag): Boolean = error("unused")
        override suspend fun deleteTag(tag: Tag) = error("unused")
        override suspend fun isTagOnNotes(tag: Tag): Boolean = error("unused")
        override fun navigationTags(sortAlphabetically: Boolean): Flow<List<Tag>> = error("unused")
        override suspend fun searchTags(query: String): List<TagItem> = emptyList()
        override suspend fun suggestTags(query: String): List<String> = emptyList()
    }
}
