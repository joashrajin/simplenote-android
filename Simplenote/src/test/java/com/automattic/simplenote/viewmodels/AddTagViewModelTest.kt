package com.automattic.simplenote.viewmodels

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Observer
import androidx.lifecycle.SavedStateHandle
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.R
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.SimperiumCollaboratorsRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.usecases.ValidateTagUseCase
import com.automattic.simplenote.utils.getLocalRandomStringOfLen
import com.simperium.client.Bucket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

@ExperimentalCoroutinesApi
class AddTagViewModelTest {
    @get:Rule
    val rule = InstantTaskExecutorRule()
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val fakeTagsRepository = mock(TagsRepository::class.java)
    private val notesBucket = mock(Bucket::class.java) as Bucket<Note>
    private val collaboratorsRepository = SimperiumCollaboratorsRepository(
        notesBucket,
        coroutinesTestRule.testDispatcher
    )
    private val validateTagUseCase = ValidateTagUseCase(fakeTagsRepository, collaboratorsRepository)
    private val savedStateHandle = SavedStateHandle()
    private val viewModel = AddTagViewModel(fakeTagsRepository, validateTagUseCase, savedStateHandle)

    @Test
    fun startShouldSetupUiState() {
        viewModel.start()

        assertEquals(viewModel.event.value, AddTagViewModel.Event.START)
        assertNull(viewModel.uiState.value?.errorMsg)
        assertEquals(viewModel.uiState.value!!.tagName, "")
    }

    @Test
    fun repeatedStartShouldPreserveUiStateAndNotReemitStartEvent() = runTest {
        val tagName = "tag1"
        `when`(fakeTagsRepository.isTagValid(tagName)).thenReturn(true)
        `when`(fakeTagsRepository.isTagMissing(tagName)).thenReturn(true)

        val events = mutableListOf<AddTagViewModel.Event>()
        val observer = Observer<AddTagViewModel.Event> { events.add(it) }
        viewModel.event.observeForever(observer)
        try {
            viewModel.start()
            viewModel.updateUiState(tagName)
            viewModel.start()

            assertEquals(listOf(AddTagViewModel.Event.START), events)
            assertEquals(tagName, viewModel.uiState.value?.tagName)
            assertNull(viewModel.uiState.value?.errorMsg)
        } finally {
            viewModel.event.removeObserver(observer)
        }
    }

    @Test
    fun restoredStartShouldSkipInitialBlankUiStateAndStartEvent() {
        val restoredHandle = SavedStateHandle(mapOf("started" to true))
        val restoredViewModel = AddTagViewModel(fakeTagsRepository, validateTagUseCase, restoredHandle)

        restoredViewModel.start()

        assertNull(restoredViewModel.uiState.value)
        assertNull(restoredViewModel.event.value)
    }

    @Test
    fun validateEmptyTag() = runTest {
        viewModel.updateUiState("")

        assertEquals(viewModel.uiState.value?.errorMsg, R.string.tag_error_empty)
        verify(fakeTagsRepository, never()).isTagMissing(any())
    }

    @Test
    fun validateSpaceTag() = runTest {
        viewModel.updateUiState("tag 5")

        assertEquals(viewModel.uiState.value?.errorMsg, R.string.tag_error_spaces)
        verify(fakeTagsRepository, never()).isTagMissing(any())
    }

    @Test
    fun validateTooLongTag() = runTest {
        val randomLongTag = getLocalRandomStringOfLen(279)

        viewModel.updateUiState(randomLongTag)

        assertEquals(viewModel.uiState.value?.errorMsg, R.string.tag_error_length)
        verify(fakeTagsRepository, never()).isTagMissing(any())
    }

    @Test
    fun validateTagExists() = runTest {
        val tagName = "tag1"
        `when`(fakeTagsRepository.isTagValid(tagName)).thenReturn(true)
        `when`(fakeTagsRepository.isTagMissing(tagName)).thenReturn(false)

        viewModel.updateUiState(tagName)

        assertEquals(viewModel.uiState.value?.errorMsg, R.string.tag_error_exists)
    }

    @Test
    fun validateTagIsCollaborator() = runTest {
        val tagName = "tag1@email.com"
        `when`(fakeTagsRepository.isTagValid(tagName)).thenReturn(true)

        viewModel.updateUiState(tagName)

        assertEquals(viewModel.uiState.value?.errorMsg, R.string.tag_error_collaborator)
        verify(fakeTagsRepository, never()).isTagMissing(any())
    }

    @Test
    fun validateValidTag() = runTest {
        val tagName = "tag1"
        `when`(fakeTagsRepository.isTagValid(tagName)).thenReturn(true)
        `when`(fakeTagsRepository.isTagMissing(tagName)).thenReturn(true)

        viewModel.updateUiState(tagName)

        assertNull(viewModel.uiState.value?.errorMsg)
    }

    @Test
    fun saveTagCorrectly() = runTest {
        val tagName = "tag1"
        viewModel.updateUiState(tagName)
        `when`(fakeTagsRepository.saveTagAsync(tagName)).thenReturn(true)

        viewModel.saveTag()

        assertEquals(viewModel.event.value, AddTagViewModel.Event.FINISH)
    }

    @Test
    fun saveTagWithError() = runTest {
        val tagName = "tag1"
        viewModel.updateUiState(tagName)
        `when`(fakeTagsRepository.saveTagAsync(tagName)).thenReturn(false)

        viewModel.saveTag()

        assertEquals(viewModel.event.value, AddTagViewModel.Event.SHOW_ERROR)
    }

    @Test
    fun updateUiStateCancelsSupersededExistenceCheckAndNeverEmitsStaleResult() = runTest {
        val firstGate = CompletableDeferred<Boolean>()
        val secondGate = CompletableDeferred<Boolean>()
        val gatingRepo = GatingTagsRepository(
            missingGates = mutableMapOf("first" to firstGate, "second" to secondGate)
        )
        val vm = AddTagViewModel(gatingRepo, ValidateTagUseCase(gatingRepo, collaboratorsRepository), SavedStateHandle())
        val states = mutableListOf<AddTagViewModel.UiState>()
        val observer = Observer<AddTagViewModel.UiState> { states.add(it) }
        vm.uiState.observeForever(observer)
        try {
            vm.updateUiState("first")
            vm.updateUiState("second")

            // Even if "first" resolves as existing after being superseded, it must never emit.
            firstGate.complete(false)
            assertEquals(emptyList<AddTagViewModel.UiState>(), states)

            secondGate.complete(true)
            assertEquals(listOf(AddTagViewModel.UiState("second", null)), states)
        } finally {
            vm.uiState.removeObserver(observer)
        }
    }

    @Test
    fun saveTagRejectsDuplicateTapsUntilActiveSaveCompletes() = runTest {
        val firstSave = CompletableDeferred<Boolean>()
        val secondSave = CompletableDeferred<Boolean>()
        val gatingRepo = GatingTagsRepository(saveGates = ArrayDeque(listOf(firstSave, secondSave)))
        val vm = AddTagViewModel(gatingRepo, ValidateTagUseCase(gatingRepo, collaboratorsRepository), SavedStateHandle())
        vm.updateUiState("tag1")

        vm.saveTag()
        vm.saveTag()
        assertEquals(1, gatingRepo.saveCalls)

        firstSave.complete(false)
        assertEquals(AddTagViewModel.Event.SHOW_ERROR, vm.event.value)

        vm.saveTag()
        assertEquals(2, gatingRepo.saveCalls)
        secondSave.complete(true)
        assertEquals(AddTagViewModel.Event.FINISH, vm.event.value)
    }

    @Test
    fun saveTagSavesWhatIsTypedWhileItsExistenceCheckIsStillRunning() = runTest {
        val slowCheck = CompletableDeferred<Boolean>()
        val gatingRepo = GatingTagsRepository(missingGates = mutableMapOf("test" to slowCheck))
        val vm = AddTagViewModel(gatingRepo, ValidateTagUseCase(gatingRepo, collaboratorsRepository), SavedStateHandle())
        vm.updateUiState("te")
        vm.updateUiState("test")

        vm.saveTag()

        assertEquals(listOf("test"), gatingRepo.savedNames)
        slowCheck.complete(true)
        assertEquals(AddTagViewModel.UiState("test"), vm.uiState.value)
    }

    private class GatingTagsRepository(
        private val missingGates: MutableMap<String, CompletableDeferred<Boolean>> = mutableMapOf(),
        private val saveGates: ArrayDeque<CompletableDeferred<Boolean>> = ArrayDeque(),
    ) : TagsRepository {
        var saveCalls = 0
        val savedNames = mutableListOf<String>()

        override fun saveTag(tagName: String): Boolean = true
        override suspend fun saveTagAsync(tagName: String): Boolean {
            saveCalls++
            savedNames += tagName
            return saveGates.removeFirstOrNull()?.await() ?: true
        }
        override fun isTagValid(tagName: String): Boolean = true
        override suspend fun isTagMissing(tagName: String): Boolean {
            return missingGates[tagName]?.await() ?: true
        }
        override suspend fun isTagConflict(tagName: String, oldTagName: String): Boolean = false
        override suspend fun getCanonicalTagName(tagName: String): String = tagName
        override suspend fun renameTag(tagName: String, oldTag: Tag): Boolean = true
        override suspend fun allTags(sortAlphabetically: Boolean): List<TagItem> = emptyList()
        override suspend fun searchTags(query: String, sortAlphabetically: Boolean): List<TagItem> = emptyList()
        override fun navigationTags(sortAlphabetically: Boolean): Flow<List<Tag>> = emptyFlow()
        override suspend fun suggestTags(query: String): List<String> = emptyList()
        override suspend fun deleteTag(tag: Tag) = Unit
        override suspend fun isTagOnNotes(tag: Tag): Boolean = false
        override suspend fun tagsChanged(): Flow<Boolean> = emptyFlow()
    }
}
