package com.automattic.simplenote.utils

import android.view.View
import com.automattic.simplenote.R
import com.google.android.material.snackbar.Snackbar
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class UndoBarControllerTest {
    @Test
    fun eachUndoActionUsesTheIdsCapturedWhenShown() {
        val view = mock(View::class.java)
        val firstSnackbar = mock(Snackbar::class.java)
        val secondSnackbar = mock(Snackbar::class.java)
        val firstAction = ArgumentCaptor.forClass(View.OnClickListener::class.java)
        val secondAction = ArgumentCaptor.forClass(View.OnClickListener::class.java)
        val listener = RecordingUndoListener()
        val controller = UndoBarController(listener)
        listener.controller = controller

        mockStatic(Snackbar::class.java).use { snackbar ->
            snackbar.`when`<Snackbar> {
                Snackbar.make(view, "first", Snackbar.LENGTH_LONG)
            }.thenReturn(firstSnackbar)
            snackbar.`when`<Snackbar> {
                Snackbar.make(view, "second", Snackbar.LENGTH_LONG)
            }.thenReturn(secondSnackbar)
            `when`(firstSnackbar.setAction(eq(R.string.undo), firstAction.capture())).thenReturn(firstSnackbar)
            `when`(secondSnackbar.setAction(eq(R.string.undo), secondAction.capture())).thenReturn(secondSnackbar)

            controller.deletedNoteIds = mutableListOf("note-a")
            controller.showUndoBar(view, "first")
            controller.deletedNoteIds = mutableListOf("note-b")
            controller.showUndoBar(view, "second")

            firstAction.value.onClick(view)
            secondAction.value.onClick(view)

            assertEquals(listOf(listOf("note-a"), listOf("note-b")), listener.undoCalls)
            verify(firstSnackbar).show()
            verify(secondSnackbar).show()
        }
    }

    @Test
    fun undoActionSnapshotsSourceListWhenShown() {
        val view = mock(View::class.java)
        val snackbarMock = mock(Snackbar::class.java)
        val action = ArgumentCaptor.forClass(View.OnClickListener::class.java)
        val listener = RecordingUndoListener()
        val controller = UndoBarController(listener)
        listener.controller = controller
        val deletedNoteIds = mutableListOf("note-a")

        mockStatic(Snackbar::class.java).use { snackbar ->
            snackbar.`when`<Snackbar> {
                Snackbar.make(view, "deleted", Snackbar.LENGTH_LONG)
            }.thenReturn(snackbarMock)
            `when`(snackbarMock.setAction(eq(R.string.undo), action.capture())).thenReturn(snackbarMock)

            controller.deletedNoteIds = deletedNoteIds
            deletedNoteIds.add("note-b")
            controller.showUndoBar(view, "deleted")
            deletedNoteIds.add("note-c")
            action.value.onClick(view)

            assertEquals(listOf(listOf("note-a", "note-b")), listener.undoCalls)
        }
    }

    private class RecordingUndoListener : UndoBarController.UndoListener {
        val undoCalls = mutableListOf<List<String>>()
        lateinit var controller: UndoBarController

        override fun onUndo() {
            undoCalls.add(requireNotNull(controller.deletedNoteIds).toList())
        }
    }
}
