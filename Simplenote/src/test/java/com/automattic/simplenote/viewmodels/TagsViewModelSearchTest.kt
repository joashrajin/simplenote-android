package com.automattic.simplenote.viewmodels

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.usecases.GetTagsUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class TagsViewModelSearchTest {
    @get:Rule
    val instantTaskRule = InstantTaskExecutorRule()

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private lateinit var tagsRepository: TagsRepository
    private lateinit var collaboratorsRepository: CollaboratorsRepository
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var viewModel: TagsViewModel

    private val alpha = TagItem(Tag("alpha"), 1)
    private val beta = TagItem(Tag("beta"), 2)
    private val allTags = listOf(alpha, beta)

    @Before
    fun setUp() = runTest {
        tagsRepository = mock()
        whenever(tagsRepository.tagsBeingChanged()).thenReturn(emptyFlow())
        collaboratorsRepository = mock()
        whenever(collaboratorsRepository.isValidCollaborator(any())).thenReturn(false)

        viewModelStore = ViewModelStore()
        val getTagsUseCase = GetTagsUseCase(tagsRepository, collaboratorsRepository)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return TagsViewModel(tagsRepository, getTagsUseCase) as T
            }
        }
        viewModel = ViewModelProvider(viewModelStore, factory)[TagsViewModel::class.java]
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
    }

    @Test
    fun newerSearchCancelsAndIgnoresStaleInFlightQuery() = runTest {
        val firstDeferred = CompletableDeferred<List<TagItem>>()
        val secondDeferred = CompletableDeferred<List<TagItem>>()
        val fakeRepo = object : TagsRepository by tagsRepository {
            override suspend fun allTags(sortAlphabetically: Boolean): List<TagItem> = allTags
            override suspend fun searchTags(query: String, sortAlphabetically: Boolean): List<TagItem> = when (query) {
                "a" -> firstDeferred.await()
                "be" -> secondDeferred.await()
                else -> emptyList()
            }
        }
        val localStore = ViewModelStore()
        try {
            val vm = ViewModelProvider(
                localStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        return TagsViewModel(fakeRepo, GetTagsUseCase(fakeRepo, collaboratorsRepository)) as T
                    }
                }
            )[TagsViewModel::class.java]

            vm.search("a")
            vm.search("be")

            secondDeferred.complete(listOf(beta))
            firstDeferred.complete(listOf(alpha))

            assertEquals(listOf(beta), vm.uiState.value?.tagItems)
            assertEquals("be", vm.uiState.value?.searchQuery)
            assertEquals(true, vm.uiState.value?.searchUpdate)
        } finally {
            localStore.clear()
        }
    }

    @Test
    fun closeSearchReloadsFullTagListAndDropsPendingSearch() = runTest {
        val pendingSearch = CompletableDeferred<List<TagItem>>()
        val fakeRepo = object : TagsRepository by tagsRepository {
            override suspend fun allTags(sortAlphabetically: Boolean): List<TagItem> = allTags
            override suspend fun searchTags(query: String, sortAlphabetically: Boolean): List<TagItem> =
                pendingSearch.await()
        }
        val localStore = ViewModelStore()
        try {
            val vm = ViewModelProvider(
                localStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        return TagsViewModel(fakeRepo, GetTagsUseCase(fakeRepo, collaboratorsRepository)) as T
                    }
                }
            )[TagsViewModel::class.java]

            vm.search("a")
            vm.closeSearch()
            pendingSearch.complete(listOf(alpha))

            assertEquals(allTags, vm.uiState.value?.tagItems)
            assertNull(vm.uiState.value?.searchQuery)
            assertEquals(true, vm.uiState.value?.searchUpdate)
        } finally {
            localStore.clear()
        }
    }

    @Test
    fun tagsChangedWhileSearchingPreservesActiveQueryAndPendingSearchFlag() = runTest {
        val tagsFlow = MutableSharedFlow<Boolean>()
        var searchResults = listOf(alpha)
        val fakeRepo = object : TagsRepository by tagsRepository {
            override suspend fun allTags(sortAlphabetically: Boolean): List<TagItem> = allTags
            override suspend fun searchTags(query: String, sortAlphabetically: Boolean): List<TagItem> = searchResults
            override suspend fun tagsChanged() = tagsFlow
            override fun tagsBeingChanged() = emptyFlow<Set<String>>()
        }
        val localStore = ViewModelStore()
        try {
            val vm = ViewModelProvider(
                localStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        return TagsViewModel(fakeRepo, GetTagsUseCase(fakeRepo, collaboratorsRepository)) as T
                    }
                }
            )[TagsViewModel::class.java]

            vm.startListeningTagChanges()
            vm.search("a")
            assertEquals(listOf(alpha), vm.uiState.value?.tagItems)
            assertEquals("a", vm.uiState.value?.searchQuery)

            searchResults = listOf(alpha, beta)
            tagsFlow.emit(true)

            assertEquals(listOf(alpha, beta), vm.uiState.value?.tagItems)
            assertEquals("a", vm.uiState.value?.searchQuery)
            assertEquals(false, vm.uiState.value?.searchUpdate)
        } finally {
            localStore.clear()
        }
    }

    @Test
    fun rapidSearchAfterStartFiltersCachedSnapshotWithoutRepositoryQueries() = runTest {
        var allTagsCalls = 0
        var searchTagsCalls = 0
        val fakeRepo = object : TagsRepository by tagsRepository {
            override suspend fun allTags(sortAlphabetically: Boolean): List<TagItem> {
                allTagsCalls++
                return allTags
            }

            override suspend fun searchTags(query: String, sortAlphabetically: Boolean): List<TagItem> {
                searchTagsCalls++
                return emptyList()
            }
        }
        val localStore = ViewModelStore()
        try {
            val vm = ViewModelProvider(
                localStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        return TagsViewModel(fakeRepo, GetTagsUseCase(fakeRepo, collaboratorsRepository)) as T
                    }
                }
            )[TagsViewModel::class.java]

            vm.start()
            assertEquals(1, allTagsCalls)
            assertEquals(0, searchTagsCalls)

            vm.search("a")
            assertEquals(allTags, vm.uiState.value?.tagItems)
            assertEquals("a", vm.uiState.value?.searchQuery)
            assertEquals(true, vm.uiState.value?.searchUpdate)

            vm.search("AL")
            assertEquals(listOf(alpha), vm.uiState.value?.tagItems)
            assertEquals("AL", vm.uiState.value?.searchQuery)
            assertEquals(true, vm.uiState.value?.searchUpdate)

            vm.search("be")
            assertEquals(listOf(beta), vm.uiState.value?.tagItems)
            assertEquals("be", vm.uiState.value?.searchQuery)
            assertEquals(true, vm.uiState.value?.searchUpdate)

            vm.closeSearch()
            assertEquals(allTags, vm.uiState.value?.tagItems)
            assertNull(vm.uiState.value?.searchQuery)
            assertEquals(true, vm.uiState.value?.searchUpdate)

            assertEquals(1, allTagsCalls)
            assertEquals(0, searchTagsCalls)
        } finally {
            localStore.clear()
        }
    }

    @Test
    fun burstTagsChangedWhileRefreshInFlightTriggersAtMostOneFollowUpReload() = runTest {
        val tagsFlow = MutableSharedFlow<Boolean>(extraBufferCapacity = 16)
        val firstReload = CompletableDeferred<List<TagItem>>()
        val secondReload = CompletableDeferred<List<TagItem>>()
        var allTagsCalls = 0
        val fakeRepo = object : TagsRepository by tagsRepository {
            override suspend fun allTags(sortAlphabetically: Boolean): List<TagItem> {
                return when (++allTagsCalls) {
                    1 -> allTags
                    2 -> firstReload.await()
                    3 -> secondReload.await()
                    else -> allTags
                }
            }

            override suspend fun tagsChanged() = tagsFlow
        }
        val localStore = ViewModelStore()
        try {
            val vm = ViewModelProvider(
                localStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        return TagsViewModel(fakeRepo, GetTagsUseCase(fakeRepo, collaboratorsRepository)) as T
                    }
                }
            )[TagsViewModel::class.java]

            vm.start()
            vm.startListeningTagChanges()

            // Trigger first reload and burst 5 additional events while it is in flight
            tagsFlow.emit(true)
            repeat(5) {
                tagsFlow.emit(true)
            }
            assertEquals(2, allTagsCalls)

            val updated = listOf(alpha)
            firstReload.complete(updated)
            assertEquals(3, allTagsCalls)

            secondReload.complete(allTags)
            assertEquals(3, allTagsCalls)
            assertEquals(allTags, vm.uiState.value?.tagItems)
        } finally {
            localStore.clear()
        }
    }

    @Test
    fun comingBackToTheScreenReadsTheCountsAgain() = runTest {
        var counted = listOf(alpha)
        val fakeRepo = object : TagsRepository by tagsRepository {
            override suspend fun allTags(sortAlphabetically: Boolean): List<TagItem> = counted

            override suspend fun tagsChanged(): Flow<Boolean> = emptyFlow()
        }
        val localStore = ViewModelStore()
        try {
            val vm = ViewModelProvider(
                localStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        return TagsViewModel(fakeRepo, GetTagsUseCase(fakeRepo, collaboratorsRepository)) as T
                    }
                }
            )[TagsViewModel::class.java]
            vm.start()
            vm.startListeningTagChanges()
            vm.stopListeningTagChanges()

            // A sync adds a note with the tag while the screen is away. No tag changes.
            counted = listOf(alpha.copy(noteCount = alpha.noteCount + 1))
            vm.startListeningTagChanges()

            assertEquals(counted, vm.uiState.value?.tagItems)
        } finally {
            localStore.clear()
        }
    }
}
