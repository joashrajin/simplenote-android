package com.automattic.simplenote

import android.app.Application
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.viewmodels.HistoryBottomSheetUiState
import com.automattic.simplenote.viewmodels.HistoryBottomSheetViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HistoryBottomSheetDialogTest {
    private lateinit var viewModel: HistoryBottomSheetViewModel

    @Before
    fun setUp() {
        viewModel = HistoryBottomSheetViewModel()
    }

    @Test
    fun showInstallsNewNoteAndClearsOldRevisionsBeforeShowing() {
        val oldNote = mock(Note::class.java)
        val newNote = mock(Note::class.java)
        val oldRevision = mock(Note::class.java)
        viewModel.startSession(oldNote)
        viewModel.onRevisionsResult(viewModel.beginRevisionsRequest(), revisionsResult(oldRevision))

        viewModel.startSession(newNote)

        assertSame(newNote, viewModel.note)
        assertNull(viewModel.revisions)
        assertEquals(HistoryBottomSheetUiState.Loading, viewModel.uiState.value)
    }

    @Test
    fun lateOlderRequestCannotReplaceCurrentRevisions() {
        val currentNote = mock(Note::class.java)
        val olderRevision = mock(Note::class.java)
        val currentRevision = mock(Note::class.java)
        viewModel.startSession(currentNote)
        val olderGeneration = viewModel.beginRevisionsRequest()
        val currentGeneration = viewModel.beginRevisionsRequest()

        viewModel.onRevisionsResult(currentGeneration, revisionsResult(currentRevision))
        viewModel.onRevisionsResult(olderGeneration, revisionsResult(olderRevision))

        assertSame(currentRevision, viewModel.revisions!![0])
    }

    @Test
    fun completionQueuedBeforeNewRequestCannotApplyAfterIt() {
        val currentNote = mock(Note::class.java)
        val olderRevision = mock(Note::class.java)
        val deliveries = ArrayList<Runnable>()
        viewModel.startSession(currentNote)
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
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        val activity = controller.setup().get()
        val sheet = HistoryBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, Note("error-note"))

        val vm = ViewModelProvider(activity)[HistoryBottomSheetViewModel::class.java]
        vm.onRevisionsResult(vm.beginRevisionsRequest(), RevisionsResult.Failure)

        val dialog = sheet.requireDialog()
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.history_progress_bar).visibility)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.history_error_text).visibility)
    }

    private fun revisionsResult(revision: Note): RevisionsResult = RevisionsResult.Success(listOf(revision))
}
