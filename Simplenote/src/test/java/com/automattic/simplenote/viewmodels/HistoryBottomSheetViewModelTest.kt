package com.automattic.simplenote.viewmodels

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.NetworkChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify

@ExperimentalCoroutinesApi
class HistoryBottomSheetViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(StandardTestDispatcher())

    private val notesRepository = mock<NotesRepository>()
    private var isOnline = true
    private val networkChecker = NetworkChecker { isOnline }
    private val viewModel by lazy { HistoryBottomSheetViewModel(notesRepository, networkChecker) }

    private fun advanceUntilIdle() = coroutinesTestRule.testDispatcher.scheduler.advanceUntilIdle()

    private fun runCurrent() = coroutinesTestRule.testDispatcher.scheduler.runCurrent()

    @Test
    fun singleVersionNoteEmitsEmptyImmediatelyWithoutCallingRepository() {
        val requestId = viewModel.loadHistory(noteKey = "new-note", noteVersion = 1)

        assertEquals(HistoryUiState.Empty(requestId, "new-note"), viewModel.uiState.value)
        advanceUntilIdle()
        verifyNoRevisionsRequested()
    }

    @Test
    fun zeroVersionNoteEmitsEmptyImmediatelyWithoutCallingRepository() {
        val requestId = viewModel.loadHistory(noteKey = "unsynced-note", noteVersion = 0)

        assertEquals(HistoryUiState.Empty(requestId, "unsynced-note"), viewModel.uiState.value)
        advanceUntilIdle()
        verifyNoRevisionsRequested()
    }

    @Test
    fun offlineDeviceEmitsOfflineImmediatelyWithoutCallingRepository() {
        isOnline = false

        val requestId = viewModel.loadHistory(noteKey = "note-1", noteVersion = 3)

        assertEquals(HistoryUiState.Offline(requestId, "note-1"), viewModel.uiState.value)
        advanceUntilIdle()
        verifyNoRevisionsRequested()
    }

    @Test
    fun loadHistoryTransitionsFromLoadingToLoadedWhenRevisionsExist() {
        val revisions = listOf(mock<Note>(), mock<Note>())
        notesRepository.stub {
            onBlocking { getRevisions("note-1", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doReturn(RevisionsResult.Success(revisions))
        }

        val requestId = viewModel.loadHistory(noteKey = "note-1", noteVersion = 3)
        assertEquals(HistoryUiState.Loading(requestId, "note-1"), viewModel.uiState.value)

        advanceUntilIdle()

        assertEquals(HistoryUiState.Loaded(requestId, "note-1", revisions), viewModel.uiState.value)
    }

    @Test
    fun emptySuccessTransitionsFromLoadingToEmpty() {
        notesRepository.stub {
            onBlocking { getRevisions("note-1", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doReturn(RevisionsResult.Success(emptyList()))
        }

        val requestId = viewModel.loadHistory(noteKey = "note-1", noteVersion = 2)
        assertEquals(HistoryUiState.Loading(requestId, "note-1"), viewModel.uiState.value)

        advanceUntilIdle()

        assertEquals(HistoryUiState.Empty(requestId, "note-1"), viewModel.uiState.value)
    }

    @Test
    fun failureResultTransitionsFromLoadingToError() {
        notesRepository.stub {
            onBlocking { getRevisions("note-1", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doReturn(RevisionsResult.Failure)
        }

        val requestId = viewModel.loadHistory(noteKey = "note-1", noteVersion = 2)
        advanceUntilIdle()

        assertEquals(HistoryUiState.Error(requestId, "note-1"), viewModel.uiState.value)
    }

    @Test
    fun timeoutResultTransitionsFromLoadingToError() {
        notesRepository.stub {
            onBlocking { getRevisions("note-1", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doReturn(RevisionsResult.Timeout)
        }

        val requestId = viewModel.loadHistory(noteKey = "note-1", noteVersion = 2)
        advanceUntilIdle()

        assertEquals(HistoryUiState.Error(requestId, "note-1"), viewModel.uiState.value)
    }

    @Test
    fun unexpectedRepositoryExceptionTransitionsToError() {
        notesRepository.stub {
            onBlocking { getRevisions("note-1", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doSuspendableAnswer { throw IllegalStateException("boom") }
        }

        val requestId = viewModel.loadHistory(noteKey = "note-1", noteVersion = 2)
        advanceUntilIdle()

        assertEquals(HistoryUiState.Error(requestId, "note-1"), viewModel.uiState.value)
    }

    @Test
    fun retryRecoversFromOfflineOnceNetworkReturns() {
        val revisions = listOf(mock<Note>())
        notesRepository.stub {
            onBlocking { getRevisions("note-1", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doReturn(RevisionsResult.Success(revisions))
        }
        isOnline = false

        val offlineRequest = viewModel.loadHistory(noteKey = "note-1", noteVersion = 4)
        assertEquals(HistoryUiState.Offline(offlineRequest, "note-1"), viewModel.uiState.value)

        isOnline = true
        val retryRequest = viewModel.retry()!!
        assertEquals(HistoryUiState.Loading(retryRequest, "note-1"), viewModel.uiState.value)
        advanceUntilIdle()

        assertEquals(HistoryUiState.Loaded(retryRequest, "note-1", revisions), viewModel.uiState.value)
    }

    @Test
    fun retryRecoversFromError() {
        val revisions = listOf(mock<Note>())
        var calls = 0
        notesRepository.stub {
            onBlocking { getRevisions("note-1", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doSuspendableAnswer {
                    calls++
                    if (calls == 1) RevisionsResult.Failure else RevisionsResult.Success(revisions)
                }
        }

        viewModel.loadHistory(noteKey = "note-1", noteVersion = 4)
        advanceUntilIdle()
        assertEquals(HistoryUiState.Error(1L, "note-1"), viewModel.uiState.value)

        val retryRequest = viewModel.retry()!!
        advanceUntilIdle()
        assertEquals(HistoryUiState.Loaded(retryRequest, "note-1", revisions), viewModel.uiState.value)
    }

    @Test
    fun retryBeforeAnyLoadReturnsNull() {
        assertNull(viewModel.retry())
    }

    @Test
    fun newerRequestWinsWhenPreviousCallSwallowsCancellation() {
        val firstGate = CompletableDeferred<RevisionsResult>()
        val firstRevisions = listOf(mock<Note>())
        val secondRevisions = listOf(mock<Note>())
        notesRepository.stub {
            onBlocking { getRevisions("first", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doSuspendableAnswer {
                    try {
                        firstGate.await()
                    } catch (exception: CancellationException) {
                        withContext(NonCancellable) { firstGate.await() }
                    }
                }
            onBlocking { getRevisions("second", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doReturn(RevisionsResult.Success(secondRevisions))
        }

        viewModel.loadHistory(noteKey = "first", noteVersion = 3)
        runCurrent()
        val secondRequest = viewModel.loadHistory(noteKey = "second", noteVersion = 3)
        advanceUntilIdle()
        firstGate.complete(RevisionsResult.Success(firstRevisions))
        advanceUntilIdle()

        assertEquals(HistoryUiState.Loaded(secondRequest, "second", secondRevisions), viewModel.uiState.value)
    }

    @Test
    fun cancelRejectsLateResultAndResetsToIdle() {
        val gate = CompletableDeferred<RevisionsResult>()
        notesRepository.stub {
            onBlocking { getRevisions("note-1", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doSuspendableAnswer {
                    try {
                        gate.await()
                    } catch (exception: CancellationException) {
                        withContext(NonCancellable) { gate.await() }
                    }
                }
        }

        val requestId = viewModel.loadHistory(noteKey = "note-1", noteVersion = 3)
        runCurrent()
        viewModel.cancel(requestId)
        gate.complete(RevisionsResult.Success(listOf(mock())))
        advanceUntilIdle()

        assertSame(HistoryUiState.Idle, viewModel.uiState.value)
    }

    @Test
    fun staleCancelCannotCancelReplacementRequest() {
        val firstGate = CompletableDeferred<RevisionsResult>()
        val secondGate = CompletableDeferred<RevisionsResult>()
        val secondRevisions = listOf(mock<Note>())
        var calls = 0
        notesRepository.stub {
            onBlocking { getRevisions("note-1", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doSuspendableAnswer {
                    calls++
                    if (calls == 1) {
                        try {
                            firstGate.await()
                        } catch (exception: CancellationException) {
                            withContext(NonCancellable) { firstGate.await() }
                        }
                    } else {
                        secondGate.await()
                    }
                }
        }

        val firstRequest = viewModel.loadHistory(noteKey = "note-1", noteVersion = 3)
        runCurrent()
        val secondRequest = viewModel.loadHistory(noteKey = "note-1", noteVersion = 3)
        runCurrent()
        viewModel.cancel(firstRequest)
        secondGate.complete(RevisionsResult.Success(secondRevisions))
        firstGate.complete(RevisionsResult.Failure)
        advanceUntilIdle()

        assertEquals(HistoryUiState.Loaded(secondRequest, "note-1", secondRevisions), viewModel.uiState.value)
    }

    @Test
    fun clearingViewModelCancelsAndRejectsLateResult() {
        val gate = CompletableDeferred<RevisionsResult>()
        notesRepository.stub {
            onBlocking { getRevisions("note-1", HistoryBottomSheetViewModel.MAX_REVISIONS) }
                .doSuspendableAnswer {
                    try {
                        gate.await()
                    } catch (exception: CancellationException) {
                        withContext(NonCancellable) { gate.await() }
                    }
                }
        }

        val store = ViewModelStore()
        val owner = object : ViewModelStoreOwner {
            override val viewModelStore = store
        }
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                HistoryBottomSheetViewModel(notesRepository, networkChecker) as T
        }
        val storedViewModel = ViewModelProvider(owner, factory)[HistoryBottomSheetViewModel::class.java]

        storedViewModel.loadHistory(noteKey = "note-1", noteVersion = 3)
        runCurrent()
        store.clear()
        gate.complete(RevisionsResult.Success(listOf(mock())))
        advanceUntilIdle()

        assertSame(HistoryUiState.Idle, storedViewModel.uiState.value)
    }

    private fun verifyNoRevisionsRequested() {
        notesRepository.stub {
            verify(notesRepository, never()).run {
                kotlinx.coroutines.runBlocking { getRevisions(any(), any()) }
            }
        }
    }
}
