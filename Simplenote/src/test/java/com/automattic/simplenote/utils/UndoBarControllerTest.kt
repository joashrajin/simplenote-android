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

    @Test
    fun eachUndoActionPreservesItsCapturedActionType() {
        val view = mock(View::class.java)
        val trashSnackbar = mock(Snackbar::class.java)
        val restoreSnackbar = mock(Snackbar::class.java)
        val trashAction = ArgumentCaptor.forClass(View.OnClickListener::class.java)
        val restoreAction = ArgumentCaptor.forClass(View.OnClickListener::class.java)
        val recorded = mutableListOf<Pair<List<String>, UndoBarController.UndoAction>>()
        lateinit var controller: UndoBarController
        controller = UndoBarController {
            recorded.add(requireNotNull(controller.deletedNoteIds).toList() to controller.undoAction)
        }

        mockStatic(Snackbar::class.java).use { snackbar ->
            snackbar.`when`<Snackbar> {
                Snackbar.make(view, "trashed", Snackbar.LENGTH_LONG)
            }.thenReturn(trashSnackbar)
            snackbar.`when`<Snackbar> {
                Snackbar.make(view, "restored", Snackbar.LENGTH_LONG)
            }.thenReturn(restoreSnackbar)
            `when`(trashSnackbar.setAction(eq(R.string.undo), trashAction.capture())).thenReturn(trashSnackbar)
            `when`(restoreSnackbar.setAction(eq(R.string.undo), restoreAction.capture())).thenReturn(restoreSnackbar)

            controller.deletedNoteIds = listOf("n1")
            controller.showUndoBar(view, "trashed", UndoBarController.UndoAction.RESTORE_TRASHED)
            controller.deletedNoteIds = listOf("n2", "n3")
            controller.showUndoBar(view, "restored", UndoBarController.UndoAction.TRASH_RESTORED)

            trashAction.value.onClick(view)
            restoreAction.value.onClick(view)

            assertEquals(
                listOf(
                    listOf("n1") to UndoBarController.UndoAction.RESTORE_TRASHED,
                    listOf("n2", "n3") to UndoBarController.UndoAction.TRASH_RESTORED,
                ),
                recorded,
            )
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
