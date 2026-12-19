package com.automattic.simplenote

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.automattic.simplenote.databinding.BottomSheetShareBinding
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.NetworkUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Shows the ways to share a note and reports the choice to the editor that opened it. The system can rebuild the sheet
 * without that editor: from saved state after the process was killed, or as the retained instance after a
 * configuration change the activity does not handle, such as dark mode. Such a sheet closes itself without a dialog.
 */
class ShareBottomSheetDialog() : BottomSheetDialogBase() {
    private var fragment: Fragment? = null
    private var listener: ShareSheetListener? = null
    private var isWithoutEditor = false
    private lateinit var publishButton: TextView
    private lateinit var unpublishButton: TextView
    private lateinit var wordPressButton: TextView
    private lateinit var publishedLinkContainer: View
    private lateinit var publishedUrlText: TextView
    private var publishedUrl: String = ""

    constructor(fragment: Fragment, listener: ShareSheetListener) : this() {
        this.fragment = fragment
        this.listener = listener
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)

        // The editor that showed this sheet is added while the sheet attaches. A rebuilt sheet has no editor, or
        // keeps the destroyed editor of the activity it outlived.
        isWithoutEditor = fragment?.isAdded != true
        if (isWithoutEditor) {
            fragment = null
            listener = null
            showsDialog = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // DialogFragment reads showsDialog again from the saved state.
        if (isWithoutEditor) {
            showsDialog = false
        }
    }

    override fun onStart() {
        super.onStart()

        if (isWithoutEditor) {
            dismissAllowingStateLoss()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        dialog?.let { dialog ->
            dialog.setOnDismissListener { listener?.onShareDismissed() }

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

            copyLinkButton.setOnClickListener { view ->
                val context = context ?: return@setOnClickListener
                val url = publishedUrl
                if (url.isEmpty()) {
                    return@setOnClickListener
                }

                val copied = BrowserUtils.copyToClipboard(context, url)
                if (copied) {
                    HapticFeedbackUtils.performConfirm(view)
                } else {
                    HapticFeedbackUtils.performReject(view)
                }
                listener?.onShareCopyLinkClicked(copied)
                dismissAllowingStateLoss()
            }

            openLinkButton.setOnClickListener {
                val context = context ?: return@setOnClickListener
                val url = publishedUrl
                if (url.isEmpty()) {
                    return@setOnClickListener
                }

                BrowserUtils.launchBrowserOrShowError(context, url)
                dismissAllowingStateLoss()
            }

            collaborateButton.setOnClickListener { listener?.onShareCollaborateClicked() }

            publishButton.setOnClickListener {
                val context = context ?: return@setOnClickListener
                if (!NetworkUtils.isNetworkAvailable(context)) {
                    Toast.makeText(context, R.string.error_network_required, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }

                listener?.onSharePublishClicked()
            }

            unpublishButton.setOnClickListener {
                val context = context ?: return@setOnClickListener
                if (!NetworkUtils.isNetworkAvailable(context)) {
                    Toast.makeText(context, R.string.error_network_required, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }

                listener?.onShareUnpublishClicked()
            }

            wordPressButton.setOnClickListener { listener?.onWordPressPostClicked() }

            shareOtherButton.setOnClickListener {
                listener?.onShareOtherClicked()
                dismissAllowingStateLoss()
            }
        }

        return super.onCreateView(inflater, container, savedInstanceState)
    }

    fun show(manager: FragmentManager, note: Note?) {
        if (note == null || fragment?.isAdded != true || manager.isStateSaved ||
            isAdded || manager.findFragmentByTag(TAG) != null
        ) {
            return
        }

        showNow(manager, TAG)

        if (note.isPublished) {
            publishedUrl = note.publishedUrl
            publishedUrlText.text = publishedUrl
            publishedLinkContainer.visibility = View.VISIBLE
            publishButton.visibility = View.GONE
            unpublishButton.visibility = View.VISIBLE
        } else {
            publishedUrl = ""
            publishedUrlText.text = ""
            publishedLinkContainer.visibility = View.GONE
            publishButton.visibility = View.VISIBLE
            unpublishButton.visibility = View.GONE
        }
    }

    interface ShareSheetListener {
        fun onShareCollaborateClicked()
        fun onShareCopyLinkClicked(copied: Boolean) {}
        fun onShareDismissed()
        fun onShareOtherClicked()
        fun onSharePublishClicked()
        fun onShareUnpublishClicked()
        fun onWordPressPostClicked()
    }

    companion object {
        @JvmField
        val TAG: String = ShareBottomSheetDialog::class.java.simpleName
    }
}
