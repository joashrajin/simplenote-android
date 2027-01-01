package com.automattic.simplenote.viewmodels

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import org.mockito.kotlin.wheneverBlocking

@ExperimentalCoroutinesApi
class TagDialogViewModelTest {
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
    private val viewModel = TagDialogViewModel(fakeTagsRepository, validateTagUseCase)
    private val tagName = "tag1"
    private val tag = Tag(tagName).apply {
        name = tagName
        setIndex(0)
    }

    @Before
    fun setup() {
        viewModel.start(tag)
    }

    @Test
    fun startShouldSetupUiState() {
        assertNull(viewModel.uiState.value?.errorMsg)
        assertEquals(viewModel.uiState.value?.tagName, tagName)
        assertEquals(viewModel.uiState.value?.oldTag, tag)
    }

    @Test
    fun closeShouldTriggerEventClose() {
        viewModel.close()

        assertEquals(viewModel.event.value, TagDialogEvent.CloseEvent)
    }

    @Test
    fun validateEmptyTag() {
        viewModel.updateUiState("")

        assertEquals(viewModel.uiState.value?.errorMsg, R.string.tag_error_empty)
    }

    @Test
    fun validateSpaceTag() {
        viewModel.updateUiState("tag 5")

        assertEquals(viewModel.uiState.value?.errorMsg, R.string.tag_error_spaces)
    }

    @Test
    fun validateTooLongTag() {
        val randomLongTag = getLocalRandomStringOfLen(279)

        viewModel.updateUiState(randomLongTag)

        assertEquals(viewModel.uiState.value?.errorMsg, R.string.tag_error_length)
    }

    @Test
    fun validateTagIsCollaborator() {
        val tagName = "tag1@email.com"
        whenever(fakeTagsRepository.isTagValid(tagName)).thenReturn(true)

        viewModel.updateUiState(tagName)

        assertEquals(viewModel.uiState.value?.errorMsg, R.string.tag_error_collaborator)
    }

    @Test
    fun validateValidTag() = runTest {
        val hewTagName = "tag2"
        whenever(fakeTagsRepository.isTagValid(hewTagName)).thenReturn(true)

        viewModel.updateUiState(hewTagName)

        assertNull(viewModel.uiState.value?.errorMsg)
        verify(fakeTagsRepository, never()).isTagMissing(any())
        verify(fakeTagsRepository, never()).isTagConflict(any(), any())
    }

    @Test
    fun editTagWithSameName() {
        viewModel.updateUiState(tagName)

        viewModel.renameTagIfValid()

        assertTrue(viewModel.event.value is TagDialogEvent.FinishEvent)
    }

    @Test
    fun editTagWithNewName() = runTest {
        val newTagName = "tag2"
        viewModel.updateUiState(newTagName)
        whenever(fakeTagsRepository.isTagConflict(newTagName, tagName)).thenReturn(false)
        wheneverBlocking { fakeTagsRepository.renameTag(newTagName, tag) }.thenReturn(true)

        viewModel.renameTagIfValid()

        assertEquals(viewModel.uiState.value?.tagName, newTagName)
        assertTrue(viewModel.event.value is TagDialogEvent.FinishEvent)
    }

    @Test
    fun editTagWithConflict() = runTest {
        val newTagName = "tag2"
        viewModel.updateUiState(newTagName)
        whenever(fakeTagsRepository.isTagConflict(newTagName, tagName)).thenReturn(true)
        whenever(fakeTagsRepository.getCanonicalTagName(newTagName)).thenReturn(newTagName)

        viewModel.renameTagIfValid()

        assertEquals(viewModel.uiState.value?.tagName, newTagName)
        assertTrue(viewModel.event.value is TagDialogEvent.ConflictEvent)
        assertEquals((viewModel.event.value as TagDialogEvent.ConflictEvent).canonicalTagName, newTagName)
        assertEquals((viewModel.event.value as TagDialogEvent.ConflictEvent).oldTagName, tagName)
    }

    @Test
    fun editTagWithError() = runTest {
        val newTagName = "tag2"
        viewModel.updateUiState(newTagName)
        whenever(fakeTagsRepository.isTagConflict(newTagName, tagName)).thenReturn(false)
        wheneverBlocking { fakeTagsRepository.renameTag(newTagName, tag) }.thenReturn(false)

        viewModel.renameTagIfValid()

        assertEquals(viewModel.uiState.value?.tagName, newTagName)
        assertTrue(viewModel.event.value is TagDialogEvent.ShowErrorEvent)
    }

    @Test
    fun renameTagValid() = runTest {
        val newTagName = "tag2"
        viewModel.updateUiState(newTagName)
        wheneverBlocking { fakeTagsRepository.renameTag(newTagName, tag) }.thenReturn(true)

        viewModel.renameTag()

        assertEquals(viewModel.uiState.value?.tagName, newTagName)
        assertTrue(viewModel.event.value is TagDialogEvent.FinishEvent)
    }

    @Test
    fun renameTagError() = runTest {
        val newTagName = "tag2"
        viewModel.updateUiState(newTagName)
        wheneverBlocking { fakeTagsRepository.renameTag(newTagName, tag) }.thenReturn(false)

        viewModel.renameTag()

        assertEquals(viewModel.uiState.value?.tagName, newTagName)
        assertTrue(viewModel.event.value is TagDialogEvent.ShowErrorEvent)
    }

    @Test
    fun renameTagIfValidRejectsDuplicateTapsWhileInFlight() = runTest {
        val conflictGate = CompletableDeferred<Boolean>()
        val renameGate = CompletableDeferred<Boolean>()
        val gatingRepo = GatingTagsRepository(conflictGate = conflictGate, renameGate = renameGate)
        val vm = TagDialogViewModel(gatingRepo, ValidateTagUseCase(gatingRepo, collaboratorsRepository))
        vm.start(tag)
        vm.updateUiState("tag2")

        vm.renameTagIfValid()
        vm.renameTagIfValid()
        vm.renameTag()

        assertEquals(1, gatingRepo.conflictCalls)
        assertEquals(0, gatingRepo.renameCalls)

        conflictGate.complete(false)
        assertEquals(1, gatingRepo.renameCalls)

        vm.renameTagIfValid()
        assertEquals(1, gatingRepo.conflictCalls)
        assertEquals(1, gatingRepo.renameCalls)

        renameGate.complete(true)
        assertTrue(vm.event.value is TagDialogEvent.FinishEvent)
    }

    @Test
    fun renameTagRejectsDuplicateTapsUntilActiveRenameCompletes() = runTest {
        val firstGate = CompletableDeferred<Boolean>()
        val secondGate = CompletableDeferred<Boolean>()
        val gatingRepo = GatingTagsRepository(renameGates = ArrayDeque(listOf(firstGate, secondGate)))
        val vm = TagDialogViewModel(gatingRepo, ValidateTagUseCase(gatingRepo, collaboratorsRepository))
        vm.start(tag)
        vm.updateUiState("tag2")

        vm.renameTag()
        vm.renameTag()
        assertEquals(1, gatingRepo.renameCalls)

        firstGate.complete(false)
        assertTrue(vm.event.value is TagDialogEvent.ShowErrorEvent)

        vm.renameTag()
        assertEquals(2, gatingRepo.renameCalls)
        secondGate.complete(true)
        assertTrue(vm.event.value is TagDialogEvent.FinishEvent)
    }

    @Test
    fun aSecondRenameIsIgnoredWhileOneIsRunning() {
        val rename = startRename("tag2")

        viewModel.renameTag()
        viewModel.renameTagIfValid()

        assertNull(viewModel.event.value)
        rename.complete(true)
        verifyBlocking(fakeTagsRepository) { renameTag(any(), any()) }
        assertTrue(viewModel.event.value is TagDialogEvent.FinishEvent)
    }

    @Test
    fun typingDuringARenameDoesNotAllowAnother() {
        val rename = startRename("tag2")

        viewModel.updateUiState("tag3")

        assertEquals(true, viewModel.uiState.value?.isRenaming)
        rename.complete(true)
        assertEquals(false, viewModel.uiState.value?.isRenaming)
    }

    @Test
    fun aFailedRenameCanBeTriedAgain() {
        startRename("tag2").complete(false)
        assertTrue(viewModel.event.value is TagDialogEvent.ShowErrorEvent)

        startRename("tag3").complete(true)

        assertTrue(viewModel.event.value is TagDialogEvent.FinishEvent)
    }

    private fun startRename(newTagName: String): CompletableDeferred<Boolean> {
        val result = CompletableDeferred<Boolean>()
        fakeTagsRepository.stub {
            onBlocking { renameTag(newTagName, tag) } doSuspendableAnswer { result.await() }
        }
        viewModel.updateUiState(newTagName)
        viewModel.renameTag()
        assertEquals(true, viewModel.uiState.value?.isRenaming)
        return result
    }

    private class GatingTagsRepository(
        private val conflictGate: CompletableDeferred<Boolean>? = null,
        private val renameGate: CompletableDeferred<Boolean>? = null,
        private val renameGates: ArrayDeque<CompletableDeferred<Boolean>> = ArrayDeque(),
    ) : TagsRepository {
        var conflictCalls = 0
        var renameCalls = 0

        override fun saveTag(tagName: String): Boolean = true
        override suspend fun saveTagAsync(tagName: String): Boolean = true
        override fun isTagValid(tagName: String): Boolean = true
        override suspend fun isTagMissing(tagName: String): Boolean = true
        override suspend fun isTagConflict(tagName: String, oldTagName: String): Boolean {
            conflictCalls++
            return conflictGate?.await() ?: false
        }
        override suspend fun getCanonicalTagName(tagName: String): String = tagName
        override suspend fun renameTag(tagName: String, oldTag: Tag): Boolean {
            renameCalls++
            return renameGates.removeFirstOrNull()?.await() ?: renameGate?.await() ?: true
        }
        override suspend fun allTags(sortAlphabetically: Boolean): List<TagItem> = emptyList()
        override suspend fun searchTags(query: String, sortAlphabetically: Boolean): List<TagItem> = emptyList()
        override fun navigationTags(sortAlphabetically: Boolean): Flow<List<Tag>> = emptyFlow()
        override suspend fun suggestTags(query: String): List<String> = emptyList()
        override suspend fun deleteTag(tag: Tag) = Unit
        override suspend fun isTagOnNotes(tag: Tag): Boolean = false
        override suspend fun tagsChanged(): Flow<Boolean> = emptyFlow()
    }
}
