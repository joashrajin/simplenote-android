package com.automattic.simplenote

import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.retryFailedSaves
import com.automattic.simplenote.models.takeFailureAnnouncement
import com.automattic.simplenote.models.unsavedKeys
import com.simperium.client.Bucket
import kotlinx.coroutines.launch

/** Shows [banner] while the store has no room for a note, and tries to save again when this screen resumes. */
internal fun ComponentActivity.showWhileNotesAreNotSaved(banner: TextView, notes: Bucket<Note>) {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            notes.unsavedKeys.collect { keys ->
                if (keys.isEmpty()) {
                    banner.visibility = View.GONE
                    banner.text = ""
                } else if (banner.visibility != View.VISIBLE) {
                    banner.accessibilityLiveRegion = if (notes.takeFailureAnnouncement()) {
                        View.ACCESSIBILITY_LIVE_REGION_POLITE
                    } else {
                        View.ACCESSIBILITY_LIVE_REGION_NONE
                    }
                    banner.visibility = View.VISIBLE
                    banner.setText(R.string.not_saved_storage_full)
                }
            }
        }
    }
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.RESUMED) { notes.retryFailedSaves() }
    }
}
