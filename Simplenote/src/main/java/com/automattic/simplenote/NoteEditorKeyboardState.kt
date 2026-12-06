package com.automattic.simplenote

/**
 * Decides whether the note editor should show the keyboard again when it resumes.
 *
 * Content focus alone used to decide it, but on Android 16+ predictive back lets the IME consume
 * back, so SimplenoteEditText.onKeyPreIme() never runs and the content keeps focus after the user
 * dismissed the keyboard. The same happens on every version when the keyboard is collapsed from
 * its own hide button. The focus is left alone and a pending dismissal is recorded instead.
 *
 * A hide while resumed and focused sets a pending dismissal. If the window loses focus or the
 * fragment pauses shortly after (e.g. during a Home gesture), the pending dismissal is cancelled
 * and the editor will show the keyboard again on return. If the window retains focus when the
 * IME hide completes (a user back-swipe or keyboard collapse button), the pending dismissal is
 * committed and remembered as final.
 *
 * Rotation and input method switches hide the keyboard briefly while resumed and focused, then
 * show it again, and showing it clears the dismissal.
 */
class NoteEditorKeyboardState(isDismissed: Boolean = false) {
    var isDismissed: Boolean = isDismissed
        private set

    var hasPendingDismissal: Boolean = false
        private set

    fun onKeyboardVisibilityChanged(isVisible: Boolean, isResumed: Boolean, hasWindowFocus: Boolean) {
        if (isVisible) {
            isDismissed = false
            hasPendingDismissal = false
        } else if (isResumed && hasWindowFocus) {
            hasPendingDismissal = true
        }
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) {
            hasPendingDismissal = false
        }
    }

    fun onPause() {
        hasPendingDismissal = false
    }

    fun commitPendingDismissal() {
        if (hasPendingDismissal) {
            isDismissed = true
            hasPendingDismissal = false
        }
    }

    fun shouldShowKeyboardOnResume(contentHasFocus: Boolean): Boolean = contentHasFocus && !isDismissed
}
