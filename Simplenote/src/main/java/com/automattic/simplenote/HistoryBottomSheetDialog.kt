package com.automattic.simplenote

import android.os.Bundle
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
import com.automattic.simplenote.viewmodels.HistoryBottomSheetViewModel
import com.automattic.simplenote.viewmodels.HistoryUiState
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
    private var pendingNoteVersion: Int = 0
    private var sheetState by mutableStateOf(HistorySheetState())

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

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val actions = HistorySheetActions(
            currentPosition = { viewModel?.sliderPosition ?: 0 },
            onPositionChange = ::showPosition,
            onCancel = ::cancel,
            onRestore = ::restore,
            onRetry = ::retry,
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
            val version = pendingNoteVersion
            pendingNote = null
            pendingNoteVersion = 0
            vm.startSession(noteToOpen, version)
        }

        if (savedInstanceState != null && vm.noteKey == null) {
            dismissAllowingStateLoss()
            return
        }

        vm.uiState.observe(viewLifecycleOwner, ::renderState)
        vm.isNoteLoading.observe(viewLifecycleOwner) { updateRestoreButton() }
    }


    override fun onDestroy() {
        super.onDestroy()
        // Not when the activity is rebuilt. Closing the sheet from code skips the dialog's dismiss listener.
        if (isRemoving) {
            viewModel?.onDismissed()
        }
    }

    @JvmOverloads
    fun show(manager: FragmentManager, note: Note, noteVersion: Int = runCatching { note.version }.getOrDefault(0)) {
        if (manager.isStateSaved || isAdded || manager.findFragmentByTag(TAG) != null) {
            return
        }

        pendingNote = note
        pendingNoteVersion = maxOf(runCatching { note.version }.getOrDefault(0), noteVersion)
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
            sendNoteContentUpdate(updatedNote.content)
        }
    }

    fun beginRevisionsRequest(): Long = viewModel?.beginRevisionsRequest() ?: 0L

    fun onRevisionsResult(requestGeneration: Long, result: RevisionsResult) {
        viewModel?.onRevisionsResult(requestGeneration, result)
    }

    private fun showPosition(position: Int) {
        val vm = viewModel
        // The editor takes every content it is sent as a new text, so each position is sent once.
        if (vm?.revisions == null || dialog?.isShowing == false || position == vm.sliderPosition) {
            return
        }

        HapticFeedbackUtils.performClockTick(view)
        vm.onSliderPositionChanged(position)
        vm.currentPreviewContent()?.let(::sendNoteContentUpdate)
    }

    private fun cancel() {
        viewModel?.markButtonTapped()
        sendAction(ACTION_CANCEL)
    }

    private fun restore() {
        // The button can be a frame behind the view model.
        if (viewModel?.canRestore != true) {
            return
        }

        HapticFeedbackUtils.performConfirm(view)
        viewModel?.markButtonTapped()
        sendAction(ACTION_RESTORE)
    }

    private fun retry() {
        viewModel?.retry()
    }

    private fun renderState(state: HistoryUiState) {
        sheetState = when (state) {
            HistoryUiState.Idle,
            is HistoryUiState.Loading -> sheetState.copy(status = HistoryStatus.LOADING)
            is HistoryUiState.Loaded -> loaded(state)
            is HistoryUiState.Empty -> sheetState.copy(status = HistoryStatus.EMPTY)
            is HistoryUiState.Offline -> sheetState.copy(status = HistoryStatus.OFFLINE)
            is HistoryUiState.Error -> sheetState.copy(status = HistoryStatus.ERROR)
        }
    }

    private fun loaded(state: HistoryUiState.Loaded): HistorySheetState {
        val versions = state.revisions.size
        if (versions == 0) {
            return sheetState.copy(status = HistoryStatus.EMPTY)
        }

        val position = state.sliderPosition.coerceIn(0, versions)
        val currentNote = state.note ?: viewModel?.note
        val noteDate = if (position == versions) {
            currentNote?.modificationDate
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

    private fun sendNoteContentUpdate(content: String) {
        if (!isAdded) {
            return
        }
        parentFragmentManager.setFragmentResult(
            REQUEST_KEY_UPDATE_NOTE,
            Bundle().apply { putString(RESULT_CONTENT, content) },
        )
    }

    companion object {
        @JvmField
        val TAG: String = HistoryBottomSheetDialog::class.java.simpleName

        const val REQUEST_KEY_ACTION = "history_bottom_sheet_action"
        const val REQUEST_KEY_UPDATE_NOTE = "history_bottom_sheet_update_note"
        const val RESULT_ACTION = "action"
        const val RESULT_CONTENT = "content"
        const val ACTION_SHOWN = "shown"
        const val ACTION_CANCEL = "cancel"
        const val ACTION_RESTORE = "restore"
        const val ACTION_DISMISSED = "dismissed"
    }
}
