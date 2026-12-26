package com.automattic.simplenote

import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.models.retryFailedSaves
import com.automattic.simplenote.models.takeFailureAnnouncement
import com.automattic.simplenote.models.unsavedKeys
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import kotlinx.coroutines.launch

/**
 * Shows [banner] while the store has no room for a note, and tries to save again when this screen resumes. Tapping it
 * [open]s a note that isn't saved, other than the one that [shownKey] says is on the screen.
 */
internal fun ComponentActivity.showWhileNotesAreNotSaved(
    banner: TextView,
    notes: Bucket<Note>,
    shownKey: () -> String? = { null },
    open: (Note) -> Unit,
) {
    banner.setOnClickListener {
        val key = notes.unsavedKeys.value.firstOrNull { it != shownKey() } ?: return@setOnClickListener
        try {
            open(notes.getNewest(key))
        } catch (_: BucketObjectMissingException) {
            // Stored or deleted meanwhile.
        }
    }

    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            notes.unsavedKeys.collect { keys ->
                if (keys.isEmpty()) {
                    banner.visibility = View.GONE
                    banner.text = ""
                } else {
                    if (banner.visibility != View.VISIBLE) {
                        banner.accessibilityLiveRegion = if (notes.takeFailureAnnouncement()) {
                            View.ACCESSIBILITY_LIVE_REGION_POLITE
                        } else {
                            View.ACCESSIBILITY_LIVE_REGION_NONE
                        }
                        banner.visibility = View.VISIBLE
                    }
                    val message = if (shownKey() in keys) R.string.not_saved_this_note else R.string.not_saved_a_note
                    banner.setText(message)
                }
            }
        }
    }
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.RESUMED) { notes.retryFailedSaves() }
    }
}
