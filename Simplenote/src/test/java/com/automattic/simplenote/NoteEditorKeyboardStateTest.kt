package com.automattic.simplenote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sequences below are the inset changes NoteEditorFragment forwards on device (API 35 and 37,
 * gesture navigation). The fragment forwards only changes, so shows and hides alternate. Each case
 * ends with the question onResume() asks. NoteEditorKeyboardDismissalTest covers the fragment wiring.
 */
class NoteEditorKeyboardStateTest {
    private val state = NoteEditorKeyboardState()

    @Test
    fun `keyboard dismissed by the user is not shown again on resume`() {
        state.shown()
        state.hidden()
        state.commitPendingDismissal()

        assertFalse(state.shouldShowKeyboardOnResume(contentHasFocus = true))
    }

    @Test
    fun `keyboard up then Home then Recents shows keyboard again`() {
        state.shown()
        state.hidden(isResumed = true, hasWindowFocus = true) // IME hides as Home gesture starts
        state.onWindowFocusChanged(false) // Window focus lost as Home completes
        state.onPause() // Editor pauses

        assertTrue(state.shouldShowKeyboardOnResume(contentHasFocus = true))
    }

    @Test
    fun `keyboard up then back-swipe dismiss then Home then Recents stays dismissed`() {
        state.shown()
        state.hidden(isResumed = true, hasWindowFocus = true) // User swipes back / presses down arrow
        state.commitPendingDismissal() // User stays in editor, IME hide settles
        state.onWindowFocusChanged(false) // User later presses Home
        state.onPause()

        assertFalse(state.shouldShowKeyboardOnResume(contentHasFocus = true))
    }

    @Test
    fun `keyboard hidden by the editor pausing is shown again on resume`() {
        state.shown()
        state.hidden(isResumed = false)

        assertTrue(state.shouldShowKeyboardOnResume(contentHasFocus = true))
    }

    @Test
    fun `keyboard hidden by a dialog taking window focus is shown again on resume`() {
        state.shown()
        state.hidden(hasWindowFocus = false)

        assertTrue(state.shouldShowKeyboardOnResume(contentHasFocus = true))
    }

    @Test
    fun `rotation hides the keyboard briefly and it is still shown again on resume`() {
        state.shown()
        state.hidden()
        state.onPause()
        state.shown()

        assertTrue(state.shouldShowKeyboardOnResume(contentHasFocus = true))
    }

    @Test
    fun `switching input methods hides the keyboard briefly and it is still shown again on resume`() {
        state.shown()
        state.hidden()
        state.shown()
        state.hidden()
        state.shown()

        assertTrue(state.shouldShowKeyboardOnResume(contentHasFocus = true))
    }

    @Test
    fun `tapping the content after a dismissal shows the keyboard again on resume`() {
        state.shown()
        state.hidden()
        state.commitPendingDismissal()
        state.shown()

        assertTrue(state.shouldShowKeyboardOnResume(contentHasFocus = true))
    }

    @Test
    fun `keyboard is not shown on resume when the content has no focus`() {
        state.shown()

        assertFalse(state.shouldShowKeyboardOnResume(contentHasFocus = false))
    }

    @Test
    fun `a restored dismissal is not shown again on resume`() {
        val restored = NoteEditorKeyboardState(isDismissed = true)

        assertFalse(restored.shouldShowKeyboardOnResume(contentHasFocus = true))
    }

    private fun NoteEditorKeyboardState.shown() =
        onKeyboardVisibilityChanged(isVisible = true, isResumed = true, hasWindowFocus = true)

    private fun NoteEditorKeyboardState.hidden(isResumed: Boolean = true, hasWindowFocus: Boolean = true) =
        onKeyboardVisibilityChanged(isVisible = false, isResumed = isResumed, hasWindowFocus = hasWindowFocus)
}
