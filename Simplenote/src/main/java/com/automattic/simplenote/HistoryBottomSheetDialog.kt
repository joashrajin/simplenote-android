package com.automattic.simplenote

import android.app.Dialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.compose.HistorySheet
import com.automattic.simplenote.compose.HistorySheetActions
import com.automattic.simplenote.compose.HistorySheetState
import com.automattic.simplenote.compose.HistoryStatus
import com.automattic.simplenote.compose.SimplenoteTheme
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.viewmodels.HistoryBottomSheetUiState
import com.automattic.simplenote.viewmodels.HistoryBottomSheetViewModel
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Shows a note's earlier versions in its editor, which holds the preview and is never saved from it. The sheet comes
 * back when the system rebuilds the activity: after a configuration change its [HistoryBottomSheetViewModel] still has
 * the versions, and after the process was killed the editor loads them again, or closes the sheet if it can't. The
 * sheet never outlives its editor, which closes it when it goes.
 */
class HistoryBottomSheetDialog : BottomSheetDialogBase() {
    private var viewModel: HistoryBottomSheetViewModel? = null
    private var pendingNote: Note? = null
    private var sheetState by mutableStateOf(HistorySheetState())
    private val previewHandler = Handler(Looper.getMainLooper())
    private var pendingDragPreviewContent: String? = null
    private var isDragPreviewScheduled = false
    private var lastDragPreviewDispatchMs = Long.MIN_VALUE
    private var hasUnsettledDragPreview = false
    private val flushDragPreviewRunnable = Runnable {
        isDragPreviewScheduled = false
        val content = pendingDragPreviewContent ?: return@Runnable
        pendingDragPreviewContent = null
        if (!isAdded || dialog?.isShowing == false) {
            hasUnsettledDragPreview = false
            return@Runnable
        }
        lastDragPreviewDispatchMs = SystemClock.uptimeMillis()
        hasUnsettledDragPreview = true
        sendNoteContentUpdate(content, isDragging = true)
    }

    // From the view model and not from what is drawn: the editor's timeout asks before the next frame.
    val isHistoryLoaded: Boolean
        get() = dialog?.isShowing == true && viewModel?.isHistoryLoaded == true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            val vm = ViewModelProvider(requireActivity())[HistoryBottomSheetViewModel::class.java]
            if (vm.noteKey == null) {
                showsDialog = false
            }
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        object : BottomSheetDialog(requireContext(), theme) {
            override fun dismiss() {
                clearPendingPreviewUpdate()
                super.dismiss()
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val actions = HistorySheetActions(
            currentPosition = { viewModel?.sliderPosition ?: 0 },
            onPositionChange = { showPosition(it, isDragging = false) },
            onDragPositionChange = { showPosition(it, isDragging = true) },
            onDragFinished = ::finishDragPreview,
            onCancel = ::cancel,
            onRestore = ::restore,
        )
        // The inflater's context carries the sheet's theme, which the fragment's own does not.
        val history = ComposeView(inflater.context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                SimplenoteTheme {
                    HistorySheet(state = sheetState, actions = actions)
                }
            }
        }

        dialog?.let { currentDialog ->
            currentDialog.setOnDismissListener {
                clearPendingPreviewUpdate()
                viewModel?.onDismissed()
                sendAction(ACTION_DISMISSED)
                dismissAllowingStateLoss()
            }

            // Set peek height to full height of view (i.e. set STATE_EXPANDED) to avoid buttons
            // being off screen when bottom sheet is shown.
            currentDialog.setOnShowListener { dialogInterface ->
                val behavior: BottomSheetBehavior<FrameLayout> = (dialogInterface as BottomSheetDialog).behavior
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }

        return history
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val vm = ViewModelProvider(requireActivity())[HistoryBottomSheetViewModel::class.java]
        viewModel = vm

        pendingNote?.let { noteToOpen ->
            pendingNote = null
            vm.startSession(noteToOpen)
        }

        if (savedInstanceState != null && vm.noteKey == null) {
            dismissAllowingStateLoss()
            return
        }

        vm.uiState.observe(viewLifecycleOwner, ::renderState)
        vm.isNoteLoading.observe(viewLifecycleOwner) { updateRestoreButton() }
    }

    override fun onDestroyView() {
        clearPendingPreviewUpdate()
        super.onDestroyView()
    }

    override fun onDestroy() {
        clearPendingPreviewUpdate()
        super.onDestroy()
        // Not when the activity is rebuilt. Closing the sheet from code skips the dialog's dismiss listener.
        if (isRemoving) {
            viewModel?.onDismissed()
        }
    }

    fun show(manager: FragmentManager, note: Note) {
        if (manager.isStateSaved || isAdded || manager.findFragmentByTag(TAG) != null) {
            return
        }

        pendingNote = note
        showNow(manager, TAG)
        sendAction(ACTION_SHOWN)
    }

    fun didTapOnButton(): Boolean = viewModel?.didTapButton == true

    /**
     * A newer copy of the note synced while the sheet is open. It becomes the newest slider position, and the
     * editor shows it when the slider is there or the revisions have not loaded. An older revision stays in view.
     */
    fun onNoteUpdated(updatedNote: Note) {
        // Not the dialog's isShowing, which is false while the host is stopped and the sheet still open.
        val vm = viewModel
        if (!isAdded || vm == null || !vm.isSessionActive) {
            return
        }

        if (vm.onNoteUpdated(updatedNote)) {
            clearPendingPreviewUpdate()
            sendNoteContentUpdate(updatedNote.content, isDragging = false)
        }
    }

    fun beginRevisionsRequest(): Long = viewModel?.beginRevisionsRequest() ?: 0L

    fun onRevisionsResult(requestGeneration: Long, result: RevisionsResult) {
        clearPendingPreviewUpdate()
        viewModel?.onRevisionsResult(requestGeneration, result)
    }

    private fun showPosition(position: Int, isDragging: Boolean) {
        val vm = viewModel
        // The editor takes every content it is sent as a new text, so each position is sent once.
        if (vm?.revisions == null || dialog?.isShowing == false || position == vm.sliderPosition) {
            return
        }

        HapticFeedbackUtils.performClockTick(view)
        vm.onSliderPositionChanged(position)
        val content = vm.currentPreviewContent() ?: return
        if (!isDragging) {
            clearPendingPreviewUpdate()
            sendNoteContentUpdate(content, isDragging = false)
            return
        }

        val now = SystemClock.uptimeMillis()
        val elapsed = if (lastDragPreviewDispatchMs == Long.MIN_VALUE) {
            DRAG_PREVIEW_THROTTLE_MS
        } else {
            now - lastDragPreviewDispatchMs
        }
        if (!isDragPreviewScheduled && elapsed >= DRAG_PREVIEW_THROTTLE_MS) {
            lastDragPreviewDispatchMs = now
            pendingDragPreviewContent = null
            hasUnsettledDragPreview = true
            sendNoteContentUpdate(content, isDragging = true)
        } else {
            pendingDragPreviewContent = content
            if (!isDragPreviewScheduled) {
                isDragPreviewScheduled = true
                val delay = (DRAG_PREVIEW_THROTTLE_MS - elapsed).coerceAtLeast(0L)
                previewHandler.postDelayed(flushDragPreviewRunnable, delay)
            }
        }
    }

    private fun finishDragPreview() {
        previewHandler.removeCallbacks(flushDragPreviewRunnable)
        isDragPreviewScheduled = false
        lastDragPreviewDispatchMs = Long.MIN_VALUE
        val pending = pendingDragPreviewContent
        pendingDragPreviewContent = null
        val hadUnsettled = hasUnsettledDragPreview
        hasUnsettledDragPreview = false
        if (dialog?.isShowing == false || view?.isAttachedToWindow == false) {
            return
        }
        if (pending != null) {
            sendNoteContentUpdate(pending, isDragging = false)
        } else if (hadUnsettled) {
            sendPreviewSettled()
        }
    }

    override fun dismiss() {
        clearPendingPreviewUpdate()
        super.dismiss()
    }

    override fun dismissAllowingStateLoss() {
        clearPendingPreviewUpdate()
        super.dismissAllowingStateLoss()
    }

    private fun flushPendingPreviewForRestore() {
        previewHandler.removeCallbacks(flushDragPreviewRunnable)
        isDragPreviewScheduled = false
        lastDragPreviewDispatchMs = Long.MIN_VALUE
        val pending = pendingDragPreviewContent
        pendingDragPreviewContent = null
        hasUnsettledDragPreview = false
        if (pending != null) {
            sendNoteContentUpdate(pending, isDragging = false)
        }
    }

    private fun clearPendingPreviewUpdate() {
        previewHandler.removeCallbacks(flushDragPreviewRunnable)
        isDragPreviewScheduled = false
        pendingDragPreviewContent = null
        lastDragPreviewDispatchMs = Long.MIN_VALUE
        hasUnsettledDragPreview = false
    }

    private fun cancel() {
        clearPendingPreviewUpdate()
        viewModel?.markButtonTapped()
        sendAction(ACTION_CANCEL)
    }

    private fun restore() {
        // The button can be a frame behind the view model.
        if (viewModel?.canRestore != true) {
            return
        }

        flushPendingPreviewForRestore()
        HapticFeedbackUtils.performConfirm(view)
        viewModel?.markButtonTapped()
        sendAction(ACTION_RESTORE)
    }

    private fun renderState(state: HistoryBottomSheetUiState) {
        sheetState = when (state) {
            HistoryBottomSheetUiState.Idle,
            HistoryBottomSheetUiState.Loading -> sheetState.copy(status = HistoryStatus.LOADING)
            is HistoryBottomSheetUiState.Loaded -> loaded(state)
            HistoryBottomSheetUiState.Error -> sheetState.copy(status = HistoryStatus.ERROR)
        }
    }

    private fun loaded(state: HistoryBottomSheetUiState.Loaded): HistorySheetState {
        val versions = state.revisions.size
        if (versions == 0) {
            return sheetState.copy(status = HistoryStatus.LOADING)
        }

        val position = state.sliderPosition.coerceIn(0, versions)
        val noteDate = if (position == versions) {
            state.note.modificationDate
        } else {
            state.revisions[position].modificationDate
        }

        return HistorySheetState(
            status = HistoryStatus.LOADED,
            date = noteDate?.let { DateTimeUtils.getDateTextString(requireContext(), it) },
            position = position,
            versions = versions,
            canRestore = viewModel?.canRestore == true,
        )
    }

    private fun updateRestoreButton() {
        sheetState = sheetState.copy(canRestore = viewModel?.canRestore == true)
    }

    private fun sendAction(action: String) {
        if (!isAdded) {
            return
        }
        parentFragmentManager.setFragmentResult(
            REQUEST_KEY_ACTION,
            Bundle().apply { putString(RESULT_ACTION, action) },
        )
    }

    private fun sendNoteContentUpdate(content: String, isDragging: Boolean = false) {
        if (!isAdded) {
            return
        }
        parentFragmentManager.setFragmentResult(
            REQUEST_KEY_UPDATE_NOTE,
            Bundle().apply {
                putString(RESULT_CONTENT, content)
                putBoolean(RESULT_IS_DRAGGING, isDragging)
            },
        )
    }

    private fun sendPreviewSettled() {
        if (!isAdded) {
            return
        }
        parentFragmentManager.setFragmentResult(REQUEST_KEY_PREVIEW_SETTLED, Bundle.EMPTY)
    }

    companion object {
        @JvmField
        val TAG: String = HistoryBottomSheetDialog::class.java.simpleName

        const val REQUEST_KEY_ACTION = "history_bottom_sheet_action"
        const val REQUEST_KEY_UPDATE_NOTE = "history_bottom_sheet_update_note"
        const val REQUEST_KEY_PREVIEW_SETTLED = "history_bottom_sheet_preview_settled"
        const val RESULT_ACTION = "action"
        const val RESULT_CONTENT = "content"
        const val RESULT_IS_DRAGGING = "is_dragging"
        const val ACTION_SHOWN = "shown"
        const val ACTION_CANCEL = "cancel"
        const val ACTION_RESTORE = "restore"
        const val ACTION_DISMISSED = "dismissed"
        internal const val DRAG_PREVIEW_THROTTLE_MS = 120L
    }
}
