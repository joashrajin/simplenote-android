package com.automattic.simplenote

import android.app.Dialog
import android.view.View
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.atomic.AtomicReference

class HistoryBottomSheetDialogTest {
    private lateinit var hostFragment: Fragment
    private lateinit var sheet: HistoryBottomSheetDialog

    @Before
    fun setUp() {
        hostFragment = mock(Fragment::class.java)
        `when`(hostFragment.isAdded).thenReturn(true)
        sheet = HistoryBottomSheetDialog(
            hostFragment,
            mock(HistoryBottomSheetDialog.HistorySheetListener::class.java),
        )
    }

    @Test
    fun showInstallsNewNoteAndClearsOldRevisionsBeforeShowing() {
        val spiedSheet = spy(sheet)
        val oldNote = mock(Note::class.java)
        val newNote = mock(Note::class.java)
        val oldRevisions = arrayListOf(mock(Note::class.java))
        ReflectionHelpers.setField(spiedSheet, "note", oldNote)
        ReflectionHelpers.setField(spiedSheet, "noteRevisionsList", oldRevisions)
        ReflectionHelpers.setField(spiedSheet, "loadingView", mock(View::class.java))
        ReflectionHelpers.setField(spiedSheet, "sliderView", mock(View::class.java))

        val noteAtShow = AtomicReference<Note?>()
        val revisionsAtShow = AtomicReference<ArrayList<Note>?>()
        doAnswer {
            noteAtShow.set(ReflectionHelpers.getField(spiedSheet, "note"))
            revisionsAtShow.set(ReflectionHelpers.getField(spiedSheet, "noteRevisionsList"))
            ReflectionHelpers.setField(spiedSheet, "noteRevisionsList", null)
            null
        }.`when`(spiedSheet).showNow(any(FragmentManager::class.java), eq(HistoryBottomSheetDialog.TAG))

        spiedSheet.show(mock(FragmentManager::class.java), newNote)

        assertSame(newNote, noteAtShow.get())
        assertNull(revisionsAtShow.get())
    }

    @Test
    fun lateOlderRequestCannotReplaceCurrentRevisions() {
        val currentNote = mock(Note::class.java)
        val olderRevision = mock(Note::class.java)
        val currentRevision = mock(Note::class.java)
        ReflectionHelpers.setField(sheet, "note", currentNote)
        val olderGeneration = sheet.beginRevisionsRequest()
        val currentGeneration = sheet.beginRevisionsRequest()

        sheet.onRevisionsResult(currentGeneration, revisionsResult(currentRevision))
        sheet.onRevisionsResult(olderGeneration, revisionsResult(olderRevision))

        val revisions = ReflectionHelpers.getField<ArrayList<Note>>(sheet, "noteRevisionsList")
        assertSame(currentRevision, revisions[0])
    }

    @Test
    fun completionQueuedBeforeNewRequestCannotApplyAfterIt() {
        val currentNote = mock(Note::class.java)
        val olderRevision = mock(Note::class.java)
        val deliveries = ArrayList<Runnable>()
        ReflectionHelpers.setField(sheet, "note", currentNote)
        val olderGeneration = sheet.beginRevisionsRequest()
        val olderResult = revisionsResult(olderRevision)

        deliveries.add(Runnable { sheet.onRevisionsResult(olderGeneration, olderResult) })
        sheet.beginRevisionsRequest()
        deliveries[0].run()

        assertNull(ReflectionHelpers.getField<ArrayList<Note>?>(sheet, "noteRevisionsList"))
    }

    @Test
    fun errorWithoutDialogDoesNotTouchDestroyedViews() {
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Failure)
    }

    @Test
    fun currentVisibleErrorReplacesLoadingState() {
        val dialog = mock(Dialog::class.java)
        val loading = mock(View::class.java)
        val error = mock(View::class.java)
        `when`(dialog.isShowing).thenReturn(true)
        ReflectionHelpers.setField(sheet, "mDialog", dialog)
        ReflectionHelpers.setField(sheet, "loadingView", loading)
        ReflectionHelpers.setField(sheet, "errorView", error)

        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Failure)

        verify(loading).visibility = View.GONE
        verify(error).visibility = View.VISIBLE
    }

    @Test
    fun emptyRevisionsResultHidesLoadingAndShowsEmptyView() {
        val dialog = mock(Dialog::class.java)
        val loading = mock(View::class.java)
        val empty = mock(View::class.java)
        val currentNote = mock(Note::class.java)
        `when`(dialog.isShowing).thenReturn(true)
        ReflectionHelpers.setField(sheet, "note", currentNote)
        ReflectionHelpers.setField(sheet, "mDialog", dialog)
        ReflectionHelpers.setField(sheet, "loadingView", loading)
        ReflectionHelpers.setField(sheet, "emptyView", empty)

        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(emptyList()))

        verify(loading).visibility = View.GONE
        verify(empty).visibility = View.VISIBLE
    }

    private fun revisionsResult(revision: Note): RevisionsResult = RevisionsResult.Success(listOf(revision))
}
