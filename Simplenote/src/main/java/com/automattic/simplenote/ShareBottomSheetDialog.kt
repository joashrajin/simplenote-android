package com.automattic.simplenote

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentManager
import com.automattic.simplenote.databinding.BottomSheetShareBinding
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.NetworkUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

class ShareBottomSheetDialog : BottomSheetDialogBase() {
    private lateinit var publishButton: TextView
    private lateinit var unpublishButton: TextView
    private lateinit var wordPressButton: TextView
    private lateinit var publishedLinkContainer: View
    private lateinit var publishedUrlText: TextView

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        dialog?.let { dialog ->
            dialog.setOnDismissListener { sendAction(ACTION_DISMISSED) }

            // Expand fully so the default peek height does not clip the action labels in landscape.
            dialog.setOnShowListener { dialogInterface ->
                val behavior = (dialogInterface as BottomSheetDialog).behavior
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }

            dialog.setContentView(R.layout.bottom_sheet_share)
            val binding = BottomSheetShareBinding.bind(dialog.findViewById(R.id.share_sheet_root))
            val collaborateButton = binding.shareCollaborateButton
            val shareOtherButton = binding.shareOtherButton
            val copyLinkButton = binding.shareCopyLinkButton
            val openLinkButton = binding.shareOpenLinkButton
            publishedLinkContainer = binding.sharePublishedLinkContainer
            publishedUrlText = binding.sharePublishedUrl
            publishButton = binding.sharePublishButton
            unpublishButton = binding.shareUnpublishButton
            wordPressButton = binding.shareWpPost

            showPublishedState()

            copyLinkButton.setOnClickListener { view ->
                val context = context ?: return@setOnClickListener
                val url = publishedUrl()
                if (url.isEmpty()) {
                    return@setOnClickListener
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

            openLinkButton.setOnClickListener {
                val context = context ?: return@setOnClickListener
                val url = publishedUrl()
                if (url.isEmpty()) {
                    return@setOnClickListener
                }

                BrowserUtils.launchBrowserOrShowError(context, url)
                dismissAllowingStateLoss()
            }

            collaborateButton.setOnClickListener { sendAction(ACTION_COLLABORATE) }

            publishButton.setOnClickListener {
                val context = context ?: return@setOnClickListener
                if (!NetworkUtils.isNetworkAvailable(context)) {
                    Toast.makeText(context, R.string.error_network_required, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }

                sendAction(ACTION_PUBLISH)
            }

            unpublishButton.setOnClickListener {
                val context = context ?: return@setOnClickListener
                if (!NetworkUtils.isNetworkAvailable(context)) {
                    Toast.makeText(context, R.string.error_network_required, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }

                sendAction(ACTION_UNPUBLISH)
            }

            wordPressButton.setOnClickListener { sendAction(ACTION_WORDPRESS_POST) }

            shareOtherButton.setOnClickListener {
                sendAction(ACTION_OTHER)
                dismissAllowingStateLoss()
            }
        }

        return super.onCreateView(inflater, container, savedInstanceState)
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
        if (::unpublishButton.isInitialized) {
            showPublishedState()
        }
    }

    private fun isPublished(): Boolean = arguments?.getBoolean(ARG_IS_PUBLISHED, false) == true

    private fun publishedUrl(): String =
        if (isPublished()) arguments?.getString(ARG_PUBLISHED_URL).orEmpty() else ""

    private fun showPublishedState() {
        val isPublished = isPublished()
        publishedUrlText.text = publishedUrl()
        publishedLinkContainer.visibility = if (isPublished) View.VISIBLE else View.GONE
        publishButton.visibility = if (isPublished) View.GONE else View.VISIBLE
        unpublishButton.visibility = if (isPublished) View.VISIBLE else View.GONE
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
