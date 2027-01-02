package com.automattic.simplenote

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.SimperiumTagsRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.usecases.GetTagsUseCase
import com.simperium.client.Bucket
import com.simperium.client.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@ExperimentalCoroutinesApi
class NavigationTagsStreamTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    @Test
    fun collectsOnlyWhileResumedAndMarksOnlyTheFirstDeliveredSnapshotAsInitial() = runTest {
        val repository = FakeTagsRepository()
        val stream = stream(repository, backgroundScope)
        val owner = TestLifecycleOwner(Lifecycle.State.STARTED, UnconfinedTestDispatcher(testScheduler))
        val received = mutableListOf<String>()

        stream.start(owner.lifecycle, { false }) { tags, isInitial ->
            received.add("${tags.single().name}:$isInitial")
        }
        runCurrent()
        assertEquals(emptyList<Boolean>(), repository.sortRequests)

        owner.currentState = Lifecycle.State.RESUMED
        runCurrent()
        repository.snapshots.emit(listOf(Tag("first")))
        runCurrent()
        repository.snapshots.emit(listOf(Tag("second")))
        runCurrent()

        owner.currentState = Lifecycle.State.STARTED
        runCurrent()
        repository.snapshots.emit(listOf(Tag("paused")))
        runCurrent()

        assertEquals(listOf(false), repository.sortRequests)
        assertEquals(listOf("first:true", "second:false"), received)
    }

    @Test
    fun resumingRereadsTheSortPreferenceAndStartsANewInitialSnapshot() = runTest {
        val repository = FakeTagsRepository()
        val stream = stream(repository, backgroundScope)
        val owner = TestLifecycleOwner(Lifecycle.State.CREATED, UnconfinedTestDispatcher(testScheduler))
        val received = mutableListOf<Boolean>()
        var sortAlphabetically = false

        stream.start(owner.lifecycle, { sortAlphabetically }) { _, isInitial ->
            received.add(isInitial)
        }
        owner.currentState = Lifecycle.State.RESUMED
        runCurrent()
        repository.snapshots.emit(listOf(Tag("manual")))
        runCurrent()

        owner.currentState = Lifecycle.State.STARTED
        runCurrent()
        sortAlphabetically = true
        owner.currentState = Lifecycle.State.RESUMED
        runCurrent()
        repository.snapshots.emit(listOf(Tag("alphabetical")))
        runCurrent()

        assertEquals(listOf(false, true), repository.sortRequests)
        assertEquals(listOf(true, true), received)
    }

    @Test
    fun deliversInitialTagListImmediatelyAndCoalescesBurstWithRepositoryDebounce() = runTest {
        val tagsBucket = mock<Bucket<Tag>>()
        val notesBucket = mock<Bucket<Note>>()
        whenever(tagsBucket.query()).thenAnswer { Query<Tag>(tagsBucket) }
        val initialCursor = mockTagsCursor(Tag("initial"))
        val burstCursor = mockTagsCursor(Tag("initial"), Tag("synced"))
        whenever(tagsBucket.searchObjects(any())).thenReturn(initialCursor, burstCursor)

        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repository = SimperiumTagsRepository(tagsBucket, notesBucket, dispatcher)
        clearInvocations(tagsBucket)

        val collaboratorsRepository = mock<CollaboratorsRepository>()
        whenever(collaboratorsRepository.isValidCollaborator(any())).thenReturn(false)
        val stream = NavigationTagsStream(GetTagsUseCase(repository, collaboratorsRepository), backgroundScope)
        val owner = TestLifecycleOwner(Lifecycle.State.STARTED, dispatcher)
        val received = mutableListOf<Pair<List<String>, Boolean>>()

        stream.start(owner.lifecycle, { false }) { tags, isInitial ->
            received.add(tags.map { it.name } to isInitial)
        }
        owner.currentState = Lifecycle.State.RESUMED
        runCurrent()

        // Initial list arrives immediately at t=0 without waiting for the 200ms debounce window.
        assertEquals(listOf(listOf("initial") to true), received)
        verify(tagsBucket, times(1)).searchObjects(any())

        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(tagsBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        repeat(100) {
            networkListener.onNetworkChange(tagsBucket, Bucket.ChangeType.INDEX, null)
            advanceTimeBy(1)
        }
        runCurrent()
        assertEquals(1, received.size)
        verify(tagsBucket, times(1)).searchObjects(any())

        advanceTimeBy(SimperiumTagsRepository.DEFAULT_CHANGE_DEBOUNCE_MS)
        runCurrent()
        assertEquals(
            listOf(listOf("initial") to true, listOf("initial", "synced") to false),
            received,
        )
        verify(tagsBucket, times(2)).searchObjects(any())
    }

    private fun mockTagsCursor(vararg tags: Tag): Bucket.ObjectCursor<Tag> {
        val tagsCursor = mock<Bucket.ObjectCursor<Tag>>()
        var index = -1
        whenever(tagsCursor.moveToNext()).thenAnswer {
            index++
            index < tags.size
        }
        whenever(tagsCursor.getObject()).thenAnswer { tags[index] }
        return tagsCursor
    }

    private fun stream(repository: FakeTagsRepository, scope: CoroutineScope): NavigationTagsStream {
        val collaboratorsRepository = mock<CollaboratorsRepository>()
        whenever(collaboratorsRepository.isValidCollaborator(any())).thenReturn(false)
        return NavigationTagsStream(
            GetTagsUseCase(repository, collaboratorsRepository),
            scope,
        )
    }

    private class FakeTagsRepository : TagsRepository {
        val snapshots = MutableSharedFlow<List<Tag>>()
        val sortRequests = mutableListOf<Boolean>()

        override fun navigationTags(sortAlphabetically: Boolean): Flow<List<Tag>> {
            sortRequests.add(sortAlphabetically)
            return snapshots
        }

        override fun saveTag(tagName: String): Boolean = false
        override suspend fun saveTagAsync(tagName: String): Boolean = false
        override fun isTagValid(tagName: String): Boolean = false
        override suspend fun isTagMissing(tagName: String): Boolean = false
        override suspend fun isTagConflict(tagName: String, oldTagName: String): Boolean = false
        override suspend fun getCanonicalTagName(tagName: String): String = tagName
        override suspend fun renameTag(tagName: String, oldTag: Tag): Boolean = false
        override suspend fun allTags(): List<TagItem> = emptyList()
        override suspend fun searchTags(query: String): List<TagItem> = emptyList()
        override suspend fun suggestTags(query: String): List<String> = emptyList()
        override suspend fun deleteTag(tag: Tag) = Unit
        override suspend fun isTagOnNotes(tag: Tag): Boolean = false
        override suspend fun tagsChanged(): Flow<Boolean> = emptyFlow()
    }
}
