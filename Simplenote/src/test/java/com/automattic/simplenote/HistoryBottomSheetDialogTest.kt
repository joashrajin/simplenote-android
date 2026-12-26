package com.automattic.simplenote

import android.app.Application
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.NetworkChecker
import com.automattic.simplenote.viewmodels.HistoryBottomSheetViewModel
import com.automattic.simplenote.viewmodels.HistoryUiState
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.stub
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HistoryBottomSheetDialogTest {
    private lateinit var notesRepository: NotesRepository
    private lateinit var viewModel: HistoryBottomSheetViewModel

    @Before
    fun setUp() {
        notesRepository = mock(NotesRepository::class.java)
        notesRepository.stub {
            onBlocking { getRevisions(any(), any()) }
                .doSuspendableAnswer { CompletableDeferred<RevisionsResult>().await() }
        }
        viewModel = HistoryBottomSheetViewModel(notesRepository, NetworkChecker { true })
        TestHistoryActivity.factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                return HistoryBottomSheetViewModel(
                    notesRepository,
                    NetworkChecker { true },
                    extras.createSavedStateHandle(),
                ) as T
            }
        }
    }

    @Test
    fun showInstallsNewNoteAndClearsOldRevisionsBeforeShowing() {
        val oldNote = mock(Note::class.java)
        val newNote = mock(Note::class.java)
        `when`(oldNote.simperiumKey).thenReturn("old-note")
        `when`(newNote.simperiumKey).thenReturn("new-note")
        `when`(newNote.version).thenReturn(2)
        val oldRevision = mock(Note::class.java)
        viewModel.startSession(oldNote, noteVersion = 2)
        viewModel.onRevisionsResult(viewModel.beginRevisionsRequest(), revisionsResult(oldRevision))

        viewModel.startSession(newNote, noteVersion = 2)

        assertSame(newNote, viewModel.note)
        assertNull(viewModel.revisions)
        assertTrue(viewModel.uiState.value is HistoryUiState.Loading)
    }

    @Test
    fun lateOlderRequestCannotReplaceCurrentRevisions() {
        val currentNote = mock(Note::class.java)
        `when`(currentNote.simperiumKey).thenReturn("current-note")
        val olderRevision = mock(Note::class.java)
        val currentRevision = mock(Note::class.java)
        viewModel.startSession(currentNote, noteVersion = 2)
        val olderGeneration = viewModel.beginRevisionsRequest()
        val currentGeneration = viewModel.beginRevisionsRequest()

        viewModel.onRevisionsResult(currentGeneration, revisionsResult(currentRevision))
        viewModel.onRevisionsResult(olderGeneration, revisionsResult(olderRevision))

        assertSame(currentRevision, viewModel.revisions!![0])
    }

    @Test
    fun completionQueuedBeforeNewRequestCannotApplyAfterIt() {
        val currentNote = mock(Note::class.java)
        `when`(currentNote.simperiumKey).thenReturn("current-note")
        val olderRevision = mock(Note::class.java)
        val deliveries = ArrayList<Runnable>()
        viewModel.startSession(currentNote, noteVersion = 2)
        val olderGeneration = viewModel.beginRevisionsRequest()
        val olderResult = revisionsResult(olderRevision)

        deliveries.add(Runnable { viewModel.onRevisionsResult(olderGeneration, olderResult) })
        viewModel.beginRevisionsRequest()
        deliveries[0].run()

        assertNull(viewModel.revisions)
    }

    @Test
    fun errorWithoutDialogDoesNotTouchDestroyedViews() {
        val sheet = HistoryBottomSheetDialog()
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Failure)
    }

    @Test
    fun currentVisibleErrorReplacesLoadingState() {
        val controller = Robolectric.buildActivity(TestHistoryActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        val activity = controller.setup().get()
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, Note("error-note"), noteVersion = 2)

        val vm = ViewModelProvider(activity)[HistoryBottomSheetViewModel::class.java]
        vm.onRevisionsResult(vm.beginRevisionsRequest(), RevisionsResult.Failure)

        val dialog = sheet.requireDialog()
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_loading_view).visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_error_view).visibility)
    }

    @Test
    fun emptyRevisionsResultHidesLoadingAndShowsEmptyView() {
        val controller = Robolectric.buildActivity(TestHistoryActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        val activity = controller.setup().get()
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, Note("empty-note"), noteVersion = 2)

        val vm = ViewModelProvider(activity)[HistoryBottomSheetViewModel::class.java]
        vm.onRevisionsResult(vm.beginRevisionsRequest(), RevisionsResult.Success(emptyList()))

        val dialog = sheet.requireDialog()
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_loading_view).visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_empty_view).visibility)
    }

    private fun revisionsResult(revision: Note): RevisionsResult = RevisionsResult.Success(listOf(revision))

    class TestHistoryActivity : FragmentActivity() {
        override val defaultViewModelProviderFactory: ViewModelProvider.Factory
            get() = factory

        companion object {
            lateinit var factory: ViewModelProvider.Factory
        }
    }
}
