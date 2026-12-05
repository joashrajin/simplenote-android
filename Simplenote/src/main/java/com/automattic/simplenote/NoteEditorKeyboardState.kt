package com.automattic.simplenote

/**
 * Decides whether the note editor should show the keyboard again when it resumes.
 *
 * Content focus alone used to decide it, but on Android 16+ predictive back lets the IME consume
 * back, so SimplenoteEditText.onKeyPreIme() never runs and the content keeps focus after the user
 * dismissed the keyboard. The same happens on every version when the keyboard is collapsed from
 * its own hide button. The focus is left alone and the dismissal is remembered instead.
 *
 * A hide counts as a dismissal only while the editor is resumed and its window has focus: the
 * editor hides the keyboard itself in onPause(), and a dialog or popup taking the window focus
 * hides it too. Rotation and input method switches hide the keyboard briefly while resumed and
 * focused, then show it again, and showing it clears the dismissal.
 */
class NoteEditorKeyboardState(isDismissed: Boolean = false) {
    var isDismissed: Boolean = isDismissed
        private set

    private var lastHideTimestamp: Long = 0L

    @JvmOverloads
    fun onKeyboardVisibilityChanged(
        isVisible: Boolean,
        isResumed: Boolean,
        hasWindowFocus: Boolean,
        timestamp: Long = System.currentTimeMillis()
    ) {
        if (isVisible) {
            isDismissed = false
            lastHideTimestamp = 0L
        } else if (isResumed && hasWindowFocus) {
            isDismissed = true
            lastHideTimestamp = timestamp
        } else {
            isDismissed = false
            lastHideTimestamp = 0L
        }
    }

    @JvmOverloads
    fun onWindowFocusChanged(hasFocus: Boolean, timestamp: Long = System.currentTimeMillis()) {
        if (!hasFocus && lastHideTimestamp > 0L && (timestamp - lastHideTimestamp) < RECENT_HIDE_THRESHOLD_MS) {
            isDismissed = false
            lastHideTimestamp = 0L
        }
    }

    @JvmOverloads
    fun onPause(timestamp: Long = System.currentTimeMillis()) {
        if (lastHideTimestamp > 0L && (timestamp - lastHideTimestamp) < RECENT_HIDE_THRESHOLD_MS) {
            isDismissed = false
            lastHideTimestamp = 0L
        }
    }

    fun commitPendingDismissal() {
        lastHideTimestamp = 0L
    }

    fun shouldShowKeyboardOnResume(contentHasFocus: Boolean): Boolean = contentHasFocus && !isDismissed

    private companion object {
        private const val RECENT_HIDE_THRESHOLD_MS = 40L
    }
}
