package com.automattic.simplenote.utils

import android.view.View
import com.automattic.simplenote.R
import com.google.android.material.snackbar.Snackbar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`
import org.mockito.kotlin.any
import org.mockito.kotlin.eq

class UndoBarControllerBehaviorTest {
    @Test
    fun showUndoBarDoesNothingWhenViewIsNull() {
        val controller = UndoBarController(null)

        mockStatic(Snackbar::class.java).use { snackbar ->
            controller.showUndoBar(null, "deleted")
            snackbar.verifyNoInteractions()
        }
    }

    @Test
    fun undoActionRestoresNullDeletedNoteIdsWhenUnset() {
        val view = mock(View::class.java)
        val snackbarMock = mock(Snackbar::class.java)
        val actionCaptor = ArgumentCaptor.forClass(View.OnClickListener::class.java)
        var undoCalled = false
        lateinit var controller: UndoBarController
        val listener = UndoBarController.UndoListener {
            undoCalled = true
            assertNull(controller.deletedNoteIds)
        }
        controller = UndoBarController(listener)

        mockStatic(Snackbar::class.java).use { snackbar ->
            snackbar.`when`<Snackbar> {
                Snackbar.make(view, "deleted", Snackbar.LENGTH_LONG)
            }.thenReturn(snackbarMock)
            `when`(snackbarMock.setAction(eq(R.string.undo), actionCaptor.capture()))
                .thenReturn(snackbarMock)

            controller.showUndoBar(view, "deleted")
            controller.deletedNoteIds = listOf("later-note")
            actionCaptor.value.onClick(view)

            assertEquals(true, undoCalled)
            assertNull(controller.deletedNoteIds)
        }
    }

    @Test
    fun undoActionDoesNotOverwriteCurrentIdsWhenListenerIsNull() {
        val view = mock(View::class.java)
        val snackbarMock = mock(Snackbar::class.java)
        val actionCaptor = ArgumentCaptor.forClass(View.OnClickListener::class.java)
        val controller = UndoBarController(null)
        controller.deletedNoteIds = listOf("first-note")

        mockStatic(Snackbar::class.java).use { snackbar ->
            snackbar.`when`<Snackbar> {
                Snackbar.make(eq(view), any<CharSequence>(), eq(Snackbar.LENGTH_LONG))
            }.thenReturn(snackbarMock)
            `when`(snackbarMock.setAction(eq(R.string.undo), actionCaptor.capture()))
                .thenReturn(snackbarMock)

            controller.showUndoBar(view, "deleted")
            controller.deletedNoteIds = listOf("second-note")
            actionCaptor.value.onClick(view)

            assertEquals(listOf("second-note"), controller.deletedNoteIds)
        }
    }
}
