package com.automattic.simplenote.viewmodels

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteTagger
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.SimperiumCollaboratorsRepository
import com.automattic.simplenote.repositories.SimperiumTagsRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.usecases.GetTagsUseCase
import com.simperium.client.Bucket
import com.simperium.client.Query
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@ExperimentalCoroutinesApi
class TagsViewModelTest {
    @get:Rule
    val rule = InstantTaskExecutorRule()
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val tagsBucket = mock(Bucket::class.java) as Bucket<Tag>
    private val notesBucket = mock(Bucket::class.java) as Bucket<Note>
    private val collaboratorsRepository = SimperiumCollaboratorsRepository(
        notesBucket,
        coroutinesTestRule.testDispatcher
    )
    private val fakeTagsRepository = mock(TagsRepository::class.java)
    private val getTagsUseCase: GetTagsUseCase = GetTagsUseCase(fakeTagsRepository, collaboratorsRepository)
    private val viewModel = TagsViewModel(fakeTagsRepository, getTagsUseCase)
    private val tagsBeingChanged = MutableStateFlow(emptySet<String>())
    private val tagItems = listOf(
        TagItem(Tag("tag1").apply { bucket = tagsBucket }, 0),
        TagItem(Tag("tag2").apply { bucket = tagsBucket }, 2),
        TagItem(Tag("tag3").apply { bucket = tagsBucket }, 5),
        TagItem(Tag("tag4").apply { bucket = tagsBucket }, 10),
        TagItem(Tag("tag5").apply { bucket = tagsBucket }, 0),
        TagItem(Tag("tag1@email.com").apply { bucket = tagsBucket }, 2),
        TagItem(Tag("tag2@email.com").apply { bucket = tagsBucket }, 1),
        TagItem(Tag("あいうえお@example.com").apply { bucket = tagsBucket }, 1),

    )

    private val expectedTagItems = listOf(
        TagItem(Tag("tag1").apply { bucket = tagsBucket }, 0),
        TagItem(Tag("tag2").apply { bucket = tagsBucket }, 2),
        TagItem(Tag("tag3").apply { bucket = tagsBucket }, 5),
        TagItem(Tag("tag4").apply { bucket = tagsBucket }, 10),
        TagItem(Tag("tag5").apply { bucket = tagsBucket }, 0),
        TagItem(Tag("あいうえお@example.com").apply { bucket = tagsBucket }, 1),
    )

    @Before
    fun setUp() {
        whenever(fakeTagsRepository.tagsBeingChanged()).thenReturn(tagsBeingChanged)
    }

    @Test
    fun aTagBeingChangedCannotBeEditedOrDeletedUntilTheChangeEnds() = runTest {
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(tagItems)
            onBlocking { tagsChanged() }.doReturn(emptyFlow())
        }
        viewModel.start()
        viewModel.startListeningTagChanges()

        // tag1 has no count, so a tap on delete would not ask first.
        tagsBeingChanged.value = setOf("tag1", "tag2")
        assertEquals(setOf("tag1", "tag2"), viewModel.uiState.value?.tagsBeingChanged)
        viewModel.clickDeleteTag(tagItems[0])
        viewModel.clickDeleteTag(tagItems[1])
        viewModel.clickEditTag(tagItems[1])
        verify(fakeTagsRepository, never()).deleteTag(any())
        assertNull(viewModel.event.value)

        // The counts of the notes are read again.
        val recounted = listOf(TagItem(tagItems[0].tag, 7))
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(recounted)
        }
        tagsBeingChanged.value = emptySet()
        assertEquals(emptySet<String>(), viewModel.uiState.value?.tagsBeingChanged)
        assertEquals(recounted, viewModel.uiState.value?.tagItems)
        viewModel.clickDeleteTag(recounted[0])
        assertEquals(TagsEvent.DeleteTagEvent(recounted[0]), viewModel.event.value)
    }

    @Test
    fun aRowIsEnabledOnlyWithItsNewNoteCount() = runTest {
        val recount = CompletableDeferred<List<TagItem>>()
        val repository = object : TagsRepository by fakeTagsRepository {
            var isCounted = true

            override suspend fun allTags() = if (isCounted) tagItems else recount.await()
            override suspend fun tagsChanged() = emptyFlow<Boolean>()
        }
        val viewModel = TagsViewModel(repository, GetTagsUseCase(repository, collaboratorsRepository))
        viewModel.start()
        viewModel.startListeningTagChanges()
        tagsBeingChanged.value = setOf("tag1")
        repository.isCounted = false

        tagsBeingChanged.value = emptySet()
        assertEquals(setOf("tag1"), viewModel.uiState.value?.tagsBeingChanged)
        viewModel.clickDeleteTag(tagItems[0])
        verify(fakeTagsRepository, never()).deleteTag(any())

        recount.complete(listOf(TagItem(tagItems[0].tag, 7)))
        assertEquals(emptySet<String>(), viewModel.uiState.value?.tagsBeingChanged)
        assertEquals(listOf(7), viewModel.uiState.value?.tagItems?.map { it.noteCount })
    }

    @Test
    fun deletingATagAsksFirstWhenItsNotesAreNotCountedYet() = runTest {
        fakeTagsRepository.stub {
            onBlocking { isTagOnNotes(any()) }.doReturn(true)
        }

        viewModel.clickDeleteTag(tagItems[0])

        assertEquals(TagsEvent.DeleteTagEvent(tagItems[0]), viewModel.event.value)
        verify(fakeTagsRepository, never()).deleteTag(any())
    }

    @Test
    fun startShouldSetupUiState() = runTest {
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(tagItems)
        }
        fakeTagsRepository.stub {
            onBlocking { tagsChanged() }.doReturn(emptyFlow())
        }

        viewModel.start()

        assertEquals(viewModel.uiState.value?.tagItems, expectedTagItems)
        assertEquals(viewModel.uiState.value?.searchUpdate, false)
        assertNull(viewModel.uiState.value?.searchQuery)
    }

    @Test
    fun whenTagsChangedWithANewTagUiStateShouldUpdate() = runTest {
        val variableTagItems = tagItems.toMutableList()
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(tagItems)
        }

        val tagsFlow = MutableSharedFlow<Boolean>()
        fakeTagsRepository.stub {
            onBlocking { tagsChanged() }.doReturn(tagsFlow)
        }
        viewModel.start()

        viewModel.startListeningTagChanges()

        assertEquals(viewModel.uiState.value?.tagItems, expectedTagItems)
        assertEquals(viewModel.uiState.value?.searchUpdate, false)
        assertNull(viewModel.uiState.value?.searchQuery)

        val newTag = TagItem(Tag("tag6"), 3)
        variableTagItems.add(newTag)
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(variableTagItems)
        }
        tagsFlow.emit(true)

        val expectedVariableTags = expectedTagItems + listOf(newTag)
        assertEquals(viewModel.uiState.value?.tagItems, expectedVariableTags)
        assertEquals(viewModel.uiState.value?.searchUpdate, false)
        assertNull(viewModel.uiState.value?.searchQuery)
    }

    @Test
    fun whenPauseIsCalledAllChangedToTagsAreNotListened() = runTest {
        val variableTagItems = expectedTagItems.toMutableList()
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(tagItems)
        }
        val tagsFlow = MutableSharedFlow<Boolean>()
        fakeTagsRepository.stub {
            onBlocking { tagsChanged() }.doReturn(tagsFlow)
        }

        viewModel.start()
        viewModel.startListeningTagChanges()

        assertEquals(viewModel.uiState.value?.tagItems, expectedTagItems)
        assertEquals(viewModel.uiState.value?.searchUpdate, false)
        assertNull(viewModel.uiState.value?.searchQuery)

        viewModel.stopListeningTagChanges()

        variableTagItems.add(TagItem(Tag("tag6"), 3))
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(variableTagItems)
        }
        tagsFlow.emit(true)

        assertEquals(viewModel.uiState.value?.tagItems, expectedTagItems)
        assertEquals(viewModel.uiState.value?.searchUpdate, false)
        assertNull(viewModel.uiState.value?.searchQuery)
    }

    @Test
    fun clickAddTagShouldTriggerAddTagEvent() {
        viewModel.clickAddTag()

        assertEquals(viewModel.event.value, TagsEvent.AddTagEvent)
    }

    @Test
    fun longClickAddTagShouldTriggerLongAddTagEvent() {
        viewModel.longClickAddTag()

        assertEquals(viewModel.event.value, TagsEvent.LongAddTagEvent)
    }

    @Test
    fun closeShouldTriggerFinishEvent() {
        viewModel.close()

        assertEquals(viewModel.event.value, TagsEvent.FinishEvent)
    }

    @Test
    fun closeSearchShouldCleanQuery() = runTest {
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(tagItems)
        }
        fakeTagsRepository.stub {
            onBlocking { tagsChanged() }.doReturn(emptyFlow())
        }
        viewModel.start()
        viewModel.closeSearch()

        assertEquals(viewModel.uiState.value?.tagItems, expectedTagItems)
        assertEquals(viewModel.uiState.value?.searchUpdate, true)
        assertNull(viewModel.uiState.value?.searchQuery)
    }

    @Test
    fun searchShouldFilterTags() = runTest {
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(tagItems)
        }
        fakeTagsRepository.stub {
            onBlocking { tagsChanged() }.doReturn(emptyFlow())
        }
        viewModel.start()

        val filteredList = listOf(tagItems[1], tagItems[6])
        val searchQuery = "tag2"
        fakeTagsRepository.stub {
            onBlocking { searchTags(any()) }.doReturn(filteredList)
        }

        viewModel.search(searchQuery)

        assertEquals(viewModel.uiState.value?.tagItems, listOf(tagItems[1]))
        assertEquals(viewModel.uiState.value?.searchUpdate, true)
        assertEquals(viewModel.uiState.value?.searchQuery, "tag2")
    }

    @Test
    fun afterAddingATagUpdateOnResultShouldUpdateUiState() = runTest {
        val mutableTagItems = expectedTagItems.toMutableList()
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(mutableTagItems)
        }
        fakeTagsRepository.stub {
            onBlocking { tagsChanged() }.doReturn(emptyFlow())
        }
        viewModel.start()

        // Add a new tag
        mutableTagItems.add(TagItem(Tag("tag10"), 2))
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(mutableTagItems)
        }

        viewModel.updateOnResult()

        assertEquals(viewModel.uiState.value?.tagItems, mutableTagItems)
        assertEquals(viewModel.uiState.value?.searchUpdate, false)
        assertNull(viewModel.uiState.value?.searchQuery)
    }

    @Test
    fun clickEditTagShouldTriggerEventEditTagEvent() {
        viewModel.clickEditTag(tagItems[0])

        assertEquals(viewModel.event.value, TagsEvent.EditTagEvent(tagItems[0]))
    }

    @Test
    fun clickDeleteTagOfTagWithNotesShouldTriggerDeleteTagEvent() {
        viewModel.clickDeleteTag(tagItems[1])

        assertEquals(viewModel.event.value, TagsEvent.DeleteTagEvent(tagItems[1]))
    }

    @Test
    fun clickDeleteTagOfTagWithoutNotesShouldDeleteTagDirectly() = runTest {
        fakeTagsRepository.stub {
            onBlocking { isTagOnNotes(any()) }.doReturn(false)
            onBlocking { deleteTag(any()) }.doReturn(Unit)
        }
        fakeTagsRepository.stub {
            onBlocking { tagsChanged() }.doReturn(flow{ emit(true) })
        }
        val updatedTags = expectedTagItems.filter { tagItem -> tagItem.tag.name != "tag1" }
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(updatedTags)
        }
        viewModel.clickDeleteTag(tagItems[0])
        verify(fakeTagsRepository).deleteTag(tagItems[0].tag)
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(updatedTags)
        }

        viewModel.updateOnResult()

        assertEquals(viewModel.uiState.value?.tagItems, updatedTags)
        assertEquals(viewModel.uiState.value?.searchUpdate, false)
        assertNull(viewModel.uiState.value?.searchQuery)
    }

    @Test
    fun longClickDeleteTagShouldTriggerLongDeleteTagEvent() {
        viewModel.longClickDeleteTag(tagItems[0])

        assertEquals(viewModel.event.value, TagsEvent.LongDeleteTagEvent(tagItems[0]))
    }

    @Test
    fun deleteTagUpdatesListOfTags() {
        fakeTagsRepository.stub {
            onBlocking { deleteTag(any()) }.doReturn(Unit)
        }
        fakeTagsRepository.stub {
            onBlocking { tagsChanged() }.doReturn(flow{ emit(true) })
        }
        val updatedTags = expectedTagItems.filter { tagItem -> tagItem.tag.name != "tag3" }
        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(updatedTags)
        }

        viewModel.deleteTag(tagItems[2])

        fakeTagsRepository.stub {
            onBlocking { allTags() }.doReturn(updatedTags)
        }

        viewModel.updateOnResult()

        assertEquals(viewModel.uiState.value?.tagItems, updatedTags)
        assertEquals(viewModel.uiState.value?.searchUpdate, false)
        assertNull(viewModel.uiState.value?.searchQuery)
    }

    @Test
    fun updatesTagCountsAccuratelyAfterRemoteNoteBurstAndDirectTagBurst() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val realTagsBucket = org.mockito.kotlin.mock<Bucket<Tag>>()
        val realNotesBucket = org.mockito.kotlin.mock<Bucket<Note>>()
        val networkListeners = mutableListOf<Bucket.OnNetworkChangeListener<Tag>>()
        val saveListeners = mutableListOf<Bucket.OnSaveObjectListener<Tag>>()
        whenever(realTagsBucket.query()).thenAnswer { Query<Tag>(realTagsBucket) }
        whenever(realNotesBucket.query()).thenAnswer { Query<Note>(realNotesBucket) }
        whenever(realTagsBucket.addOnNetworkChangeListener(any())).thenAnswer { invocation ->
            networkListeners.add(invocation.getArgument(0))
        }
        whenever(realTagsBucket.addOnSaveObjectListener(any())).thenAnswer { invocation ->
            saveListeners.add(invocation.getArgument(0))
        }
        whenever(realTagsBucket.notifyOnNetworkChangeListeners(any())).thenAnswer { invocation ->
            val type = invocation.getArgument<Bucket.ChangeType>(0)
            networkListeners.toList().forEach { it.onNetworkChange(realTagsBucket, type, null) }
        }

        val currentNotes = mutableListOf<Note>()
        val currentTags = mutableListOf(Tag("alpha"))
        whenever(realTagsBucket.searchObjects(any())).thenAnswer {
            val snapshot = currentTags.toList()
            val cursor = org.mockito.kotlin.mock<Bucket.ObjectCursor<Tag>>()
            var index = -1
            whenever(cursor.count).thenReturn(snapshot.size)
            whenever(cursor.moveToNext()).thenAnswer { ++index < snapshot.size }
            whenever(cursor.getObject()).thenAnswer { snapshot[index] }
            cursor
        }
        whenever(realNotesBucket.searchObjects(any())).thenAnswer {
            val snapshot = currentNotes.toList()
            val cursor = org.mockito.kotlin.mock<Bucket.ObjectCursor<Note>>()
            var index = -1
            whenever(cursor.moveToNext()).thenAnswer { ++index < snapshot.size }
            whenever(cursor.getObject()).thenAnswer { snapshot[index] }
            cursor
        }

        val repository = SimperiumTagsRepository(realTagsBucket, realNotesBucket, dispatcher)
        val useCase = GetTagsUseCase(repository, SimperiumCollaboratorsRepository(realNotesBucket, dispatcher))
        val vm = TagsViewModel(repository, useCase)
        val noteTagger = NoteTagger(realTagsBucket)

        vm.start()
        vm.startListeningTagChanges()
        runCurrent()
        assertEquals(listOf("alpha" to 0), vm.uiState.value?.tagItems?.map { it.tag.name to it.noteCount })
        verify(realTagsBucket, times(1)).searchObjects(any())

        // Burst of 100 remote tagged note inserts routed through NoteTagger.
        repeat(100) { index ->
            val note = Note("note-$index").apply { tags = listOf("alpha") }
            currentNotes.add(note)
            whenever(realNotesBucket.getObject("note-$index")).thenReturn(note)
            noteTagger.onNetworkChange(realNotesBucket, Bucket.ChangeType.INSERT, "note-$index")
            advanceTimeBy(1)
        }
        runCurrent()
        verify(realTagsBucket, times(1)).searchObjects(any())

        advanceTimeBy(SimperiumTagsRepository.DEFAULT_CHANGE_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf("alpha" to 100), vm.uiState.value?.tagItems?.map { it.tag.name to it.noteCount })
        verify(realTagsBucket, times(2)).searchObjects(any())

        // Burst of direct tagsBucket saves.
        currentTags.add(Tag("beta"))
        repeat(20) { index ->
            saveListeners.toList().forEach { it.onSaveObject(realTagsBucket, Tag("beta-$index")) }
            advanceTimeBy(2)
        }
        runCurrent()
        verify(realTagsBucket, times(2)).searchObjects(any())

        advanceTimeBy(SimperiumTagsRepository.DEFAULT_CHANGE_DEBOUNCE_MS)
        runCurrent()
        assertEquals(
            listOf("alpha" to 100, "beta" to 0),
            vm.uiState.value?.tagItems?.map { it.tag.name to it.noteCount },
        )
        verify(realTagsBucket, times(3)).searchObjects(any())
        vm.stopListeningTagChanges()
    }
}
