package com.automattic.simplenote

import android.app.Dialog
import android.content.DialogInterface
import android.content.DialogInterface.OnShowListener
import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.viewModels
import com.automattic.simplenote.databinding.EditTagBinding
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.utils.DialogUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.viewmodels.TagDialogEvent
import com.automattic.simplenote.viewmodels.TagDialogEvent.CloseEvent
import com.automattic.simplenote.viewmodels.TagDialogEvent.ConflictEvent
import com.automattic.simplenote.viewmodels.TagDialogEvent.FinishEvent
import com.automattic.simplenote.viewmodels.TagDialogEvent.ShowErrorEvent
import com.automattic.simplenote.viewmodels.TagDialogViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class TagDialogFragment() : AppCompatDialogFragment(), OnShowListener {
    @Inject
    lateinit var tagsBucket: Bucket<Tag>

    constructor(tag: Tag) : this() {
        arguments = Bundle().apply {
            putString(TAG_KEY_ARG, tag.simperiumKey)
        }
    }

    private val viewModel: TagDialogViewModel by viewModels()

    private var _dialogEditTag: AlertDialog? = null
    private val dialogEditTag get() = _dialogEditTag!!

    private var _binding: EditTagBinding? = null
    private val binding get() = _binding!!

    private var observersRegistered = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return buildDialog()
    }

    override fun onStart() {
        super.onStart()
        followPasscodeLock()
    }

    override fun onResume() {
        super.onResume()
        followPasscodeLock()
    }

    private fun followPasscodeLock() {
        dialog?.window?.let { DisplayUtils.disableScreenshotsIfLocked(it) }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        viewModel.uiState.removeObservers(this)
        viewModel.event.removeObservers(this)
        observersRegistered = false
        _binding = null
        _dialogEditTag = null
    }

    private fun buildDialog(): Dialog {
        val verticalInset = resources.getDimensionPixelSize(R.dimen.rename_tag_dialog_vertical_inset)
        val builder = MaterialAlertDialogBuilder(requireContext())
            .setBackgroundInsetTop(verticalInset)
            .setBackgroundInsetBottom(verticalInset)
        _binding = EditTagBinding.inflate(LayoutInflater.from(builder.context))
        _dialogEditTag = builder
            .setView(binding.root)
            .setTitle(R.string.rename_tag)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()

        dialogEditTag.window?.setSoftInputMode(softInputMode(resources.configuration))
        dialogEditTag.setOnShowListener(this)
        binding.inputTagName.editText?.doAfterTextChanged { s -> viewModel.updateUiState(s.toString()) }

        return dialogEditTag
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The activity handles a turned screen itself, so an open dialog is not built again.
        _dialogEditTag?.window?.setSoftInputMode(softInputMode(newConfig))
    }

    // A very short window has no room for the dialog above the keyboard, so pan to the field, as 2.40 did.
    // Resize is named too: a mode that leaves it unspecified keeps whatever the window had before.
    @Suppress("DEPRECATION")
    private fun softInputMode(configuration: Configuration): Int {
        val adjust = if (configuration.screenHeightDp < MIN_HEIGHT_DP_TO_RESIZE) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        return WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or adjust
    }

    private fun setObservers() {
        if (observersRegistered) {
            return
        }
        observersRegistered = true

        viewModel.uiState.observe(this) { (_, _, errorMsg, isRenaming) ->
            val currentBinding = _binding ?: return@observe
            val currentDialog = _dialogEditTag ?: return@observe
            if (errorMsg != null) {
                currentBinding.inputTagName.error = getString(errorMsg)
                currentDialog.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled = false
            } else {
                currentBinding.inputTagName.error = null
                currentDialog.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled = !isRenaming
            }
        }

        viewModel.event.observe(this) { event: TagDialogEvent ->
            when (event) {
                CloseEvent, FinishEvent -> dismissAllowingStateLoss()
                ShowErrorEvent -> {
                    val context = context ?: return@observe
                    DialogUtils.showDialogWithEmail(context, context.getString(R.string.rename_tag_message))
                }
                is ConflictEvent -> {
                    if (_binding == null || _dialogEditTag == null) return@observe
                    val (canonicalTagName, oldTagName) = event
                    showDialogErrorConflict(canonicalTagName, oldTagName)
                }
            }
        }
    }

    override fun onShow(dialog: DialogInterface) {
        val tag = resolveTag() ?: run {
            dismissAllowingStateLoss()
            return
        }
        setObservers()
        startUiState(tag)
        showDialogRenameTag()
    }

    private fun startUiState(tag: Tag) {
        val existingState = viewModel.uiState.value
        val targetName = if (existingState != null && existingState.oldTag.simperiumKey == tag.simperiumKey) {
            existingState.tagName
        } else {
            viewModel.start(tag)
            tag.name
        }
        val editText = binding.inputTagName.editText
        if (editText != null && editText.text?.toString() != targetName) {
            editText.setText(targetName)
            editText.setSelection(targetName.length)
        }
    }

    private fun resolveTag(): Tag? {
        val tagKey = arguments?.getString(TAG_KEY_ARG) ?: return null
        return try {
            tagsBucket.getObject(tagKey)
        } catch (_: BucketObjectMissingException) {
            null
        }
    }

    /**
     * Change the dialog layout to show a conflict message in which the user can merge two tags or cancel the merge.
     */
    private fun showDialogErrorConflict(canonical: String, tagOld: String) {
        binding.message.text = getString(R.string.dialog_tag_conflict_message, canonical, tagOld, canonical)
        binding.message.visibility = View.VISIBLE
        binding.inputTagName.visibility = View.GONE

        dialogEditTag.setTitle(R.string.dialog_tag_conflict_title)

        val positiveButton = dialogEditTag.getButton(DialogInterface.BUTTON_POSITIVE)
        positiveButton.text = getString(R.string.dialog_tag_conflict_button_positive)
        positiveButton.visibility = View.VISIBLE
        positiveButton.setOnClickListener { viewModel.renameTag() }

        val negativeButton = dialogEditTag.getButton(DialogInterface.BUTTON_NEGATIVE)
        negativeButton.visibility = View.GONE

        val neutralButton = dialogEditTag.getButton(DialogInterface.BUTTON_NEUTRAL)
        neutralButton.text = getString(R.string.back)
        neutralButton.visibility = View.VISIBLE
        neutralButton.setOnClickListener { showDialogRenameTag() }
    }

    /**
     * Change the dialog layout to show the default view in which the user can update the tag name.
     */
    private fun showDialogRenameTag() {
        binding.message.visibility = View.GONE
        binding.inputTagName.visibility = View.VISIBLE

        dialogEditTag.setTitle(R.string.rename_tag)

        val positiveButton = dialogEditTag.getButton(DialogInterface.BUTTON_POSITIVE)
        positiveButton.text = getString(R.string.save)
        positiveButton.visibility = View.VISIBLE
        positiveButton.setOnClickListener { viewModel.renameTagIfValid() }

        val negativeButton = dialogEditTag.getButton(DialogInterface.BUTTON_NEGATIVE)
        negativeButton.text = getString(R.string.cancel)
        negativeButton.visibility = View.VISIBLE
        negativeButton.setOnClickListener { viewModel.close() }

        val neutralButton = dialogEditTag.getButton(DialogInterface.BUTTON_NEUTRAL)
        neutralButton.visibility = View.GONE
    }

    companion object {
        private const val TAG_KEY_ARG = "tag_key"
        private const val MIN_HEIGHT_DP_TO_RESIZE = 540

        @JvmField
        var DIALOG_TAG = "dialog_tag"
    }
}
