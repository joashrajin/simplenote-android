package com.automattic.simplenote

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.FragmentManager
import com.automattic.simplenote.compose.ShareSheet
import com.automattic.simplenote.compose.ShareSheetActions
import com.automattic.simplenote.compose.ShareSheetState
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.NetworkUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

class ShareBottomSheetDialog : BottomSheetDialogBase() {
    private var sheetState by mutableStateOf(ShareSheetState())

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        dialog?.setOnDismissListener { sendAction(ACTION_DISMISSED) }

        // Expand fully so the default peek height does not clip the rows in landscape.
        dialog?.setOnShowListener { dialogInterface ->
            val behavior = (dialogInterface as BottomSheetDialog).behavior
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
        }
        showPublishedState()

        val actions = ShareSheetActions(
            onCopyLink = ::copyLink,
            onOpenLink = ::openLink,
            onCollaborate = { sendAction(ACTION_COLLABORATE) },
            onPublish = { sendIfOnline(ACTION_PUBLISH) },
            onUnpublish = { sendIfOnline(ACTION_UNPUBLISH) },
            onWordPressPost = { sendAction(ACTION_WORDPRESS_POST) },
            onShare = {
                sendAction(ACTION_OTHER)
                dismissAllowingStateLoss()
            },
        )
        // The inflater's context carries the sheet's theme, which the fragment's own does not.
        return ComposeView(inflater.context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                SimplenoteTheme {
                    ShareSheet(state = sheetState, actions = actions)
                }
            }
        }
    }

    fun show(manager: FragmentManager, note: Note?) {
        if (note == null || manager.isStateSaved || isAdded || manager.findFragmentByTag(TAG) != null) {
            return
        }

        arguments = Bundle().apply {
            putBoolean(ARG_IS_PUBLISHED, note.isPublished)
            putString(ARG_PUBLISHED_URL, note.publishedUrl)
        }
        showNow(manager, TAG)
    }

    /** The note may have been published or unpublished elsewhere before the system rebuilt this sheet. */
    fun updatePublishedState(isPublished: Boolean, publishedUrl: String) {
        arguments?.apply {
            putBoolean(ARG_IS_PUBLISHED, isPublished)
            putString(ARG_PUBLISHED_URL, publishedUrl)
        }
        showPublishedState()
    }

    private fun isPublished(): Boolean = arguments?.getBoolean(ARG_IS_PUBLISHED, false) == true

    private fun publishedUrl(): String =
        if (isPublished()) arguments?.getString(ARG_PUBLISHED_URL).orEmpty() else ""

    private fun showPublishedState() {
        sheetState = ShareSheetState(isPublished = isPublished(), publishedUrl = publishedUrl())
    }

    private fun copyLink() {
        val context = context ?: return
        val view = view ?: return
        val url = publishedUrl()
        if (url.isEmpty()) {
            return
        }

        val copied = BrowserUtils.copyToClipboard(context, url)
        if (copied) {
            HapticFeedbackUtils.performConfirm(view)
        } else {
            HapticFeedbackUtils.performReject(view)
        }
        sendAction(ACTION_COPY_LINK, copied)
        dismissAllowingStateLoss()
    }

    private fun openLink() {
        val context = context ?: return
        val url = publishedUrl()
        if (url.isEmpty()) {
            return
        }

        BrowserUtils.launchBrowserOrShowError(context, url)
        dismissAllowingStateLoss()
    }

    private fun sendIfOnline(action: String) {
        val context = context ?: return
        if (!NetworkUtils.isNetworkAvailable(context)) {
            Toast.makeText(context, R.string.error_network_required, Toast.LENGTH_LONG).show()
            return
        }

        sendAction(action)
    }

    private fun sendAction(action: String, copied: Boolean = false) {
        if (!isAdded) {
            return
        }
        parentFragmentManager.setFragmentResult(
            REQUEST_KEY,
            Bundle().apply {
                putString(RESULT_ACTION, action)
                putBoolean(RESULT_COPIED, copied)
            },
        )
    }

    companion object {
        @JvmField
        val TAG: String = ShareBottomSheetDialog::class.java.simpleName

        const val REQUEST_KEY = "share_bottom_sheet_action"
        const val RESULT_ACTION = "action"
        const val RESULT_COPIED = "copied"
        const val ACTION_COLLABORATE = "collaborate"
        const val ACTION_COPY_LINK = "copy_link"
        const val ACTION_DISMISSED = "dismissed"
        const val ACTION_OTHER = "other"
        const val ACTION_PUBLISH = "publish"
        const val ACTION_UNPUBLISH = "unpublish"
        const val ACTION_WORDPRESS_POST = "wordpress_post"

        private const val ARG_IS_PUBLISHED = "is_published"
        private const val ARG_PUBLISHED_URL = "published_url"
    }
}
