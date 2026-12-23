package com.automattic.simplenote

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.viewmodels.HistoryBottomSheetViewModel
import com.automattic.simplenote.viewmodels.HistoryUiState
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Calendar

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
    private var historySeekBar: SeekBar? = null
    private var historyDate: TextView? = null
    private var buttonRestore: View? = null
    private var loadingView: View? = null
    private var emptyView: View? = null
    private var offlineView: View? = null
    private var errorView: View? = null
    private var sliderView: View? = null
    private var isBindingState: Boolean = false

    val isHistoryLoaded: Boolean
        get() = dialog?.isShowing == true && sliderView?.visibility == View.VISIBLE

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
        @SuppressLint("InflateParams")
        val history = inflater.inflate(R.layout.bottom_sheet_history, null, false)
        historyDate = history.findViewById(R.id.history_date)
        historySeekBar = history.findViewById(R.id.seek_bar)
        loadingView = history.findViewById(R.id.history_loading_view)
        emptyView = history.findViewById(R.id.history_empty_view)
        offlineView = history.findViewById(R.id.history_offline_view)
        errorView = history.findViewById(R.id.history_error_view)
        sliderView = history.findViewById(R.id.history_slider_view)

        historySeekBar?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (isBindingState) {
                    return
                }
                val vm = viewModel
                val revisions = vm?.revisions
                if (revisions == null || dialog?.isShowing == false) {
                    return
                }

                if (fromUser) {
                    HapticFeedbackUtils.performClockTick(seekBar)
                }

                vm.onSliderPositionChanged(progress)

                var noteDate: Calendar? = null
                val currentNote = vm.note
                if (progress == revisions.size && currentNote != null) {
                    sendNoteContentUpdate(currentNote.content)
                    noteDate = currentNote.modificationDate
                } else if (progress < revisions.size) {
                    val revisedNote = revisions[progress]
                    noteDate = revisedNote.modificationDate
                    sendNoteContentUpdate(revisedNote.content)
                }
                updateRestoreButton()

                if (noteDate != null) {
                    historyDate?.text = DateTimeUtils.getDateTextString(requireContext(), noteDate)
                    historyDate?.visibility = View.VISIBLE
                } else {
                    historyDate?.visibility = View.GONE
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })

        val closeClickListener = View.OnClickListener {
            viewModel?.markButtonTapped()
            sendAction(ACTION_CANCEL)
        }
        history.findViewById<View>(R.id.cancel_history_button).setOnClickListener(closeClickListener)
        history.findViewById<View>(R.id.history_loading_close_button).setOnClickListener(closeClickListener)
        history.findViewById<View>(R.id.history_empty_close_button).setOnClickListener(closeClickListener)
        history.findViewById<View>(R.id.history_offline_close_button).setOnClickListener(closeClickListener)
        history.findViewById<View>(R.id.history_error_close_button).setOnClickListener(closeClickListener)

        val retryClickListener = View.OnClickListener {
            viewModel?.retry()
        }
        history.findViewById<View>(R.id.history_offline_retry_button).setOnClickListener(retryClickListener)
        history.findViewById<View>(R.id.history_error_retry_button).setOnClickListener(retryClickListener)

        buttonRestore = history.findViewById<View>(R.id.restore_history_button).apply {
            setOnClickListener { v ->
                HapticFeedbackUtils.performConfirm(v)
                viewModel?.markButtonTapped()
                sendAction(ACTION_RESTORE)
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

    override fun onDestroyView() {
        historySeekBar?.setOnSeekBarChangeListener(null)
        historySeekBar = null
        historyDate = null
        buttonRestore = null
        loadingView = null
        emptyView = null
        offlineView = null
        errorView = null
        sliderView = null
        super.onDestroyView()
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

    private fun renderState(state: HistoryUiState) {
        when (state) {
            HistoryUiState.Idle,
            is HistoryUiState.Loading -> renderLoading()

            is HistoryUiState.Loaded -> {
                val totalRevs = state.revisions.size
                if (totalRevs > 0) {
                    val position = state.sliderPosition.coerceIn(0, totalRevs)
                    isBindingState = true
                    try {
                        historySeekBar?.max = totalRevs
                        historySeekBar?.progress = position
                    } finally {
                        isBindingState = false
                    }

                    updateRestoreButton()
                    val currentNote = state.note ?: viewModel?.note
                    val noteDate = if (position == totalRevs) {
                        currentNote?.modificationDate
                    } else {
                        state.revisions[position].modificationDate
                    }

                    if (noteDate != null) {
                        historyDate?.text = DateTimeUtils.getDateTextString(requireContext(), noteDate)
                        historyDate?.visibility = View.VISIBLE
                    } else {
                        historyDate?.visibility = View.GONE
                    }

                    loadingView?.visibility = View.GONE
                    emptyView?.visibility = View.GONE
                    offlineView?.visibility = View.GONE
                    errorView?.visibility = View.GONE
                    sliderView?.visibility = View.VISIBLE
                } else {
                    renderEmpty()
                }
            }

            is HistoryUiState.Empty -> renderEmpty()

            is HistoryUiState.Offline -> renderOffline()

            is HistoryUiState.Error -> renderError()
        }
    }

    private fun renderLoading() {
        loadingView?.visibility = View.VISIBLE
        emptyView?.visibility = View.GONE
        offlineView?.visibility = View.GONE
        errorView?.visibility = View.GONE
        sliderView?.visibility = View.GONE
    }

    private fun renderEmpty() {
        loadingView?.visibility = View.GONE
        emptyView?.visibility = View.VISIBLE
        offlineView?.visibility = View.GONE
        errorView?.visibility = View.GONE
        sliderView?.visibility = View.GONE
    }

    private fun renderOffline() {
        loadingView?.visibility = View.GONE
        emptyView?.visibility = View.GONE
        offlineView?.visibility = View.VISIBLE
        errorView?.visibility = View.GONE
        sliderView?.visibility = View.GONE
    }

    private fun renderError() {
        loadingView?.visibility = View.GONE
        emptyView?.visibility = View.GONE
        offlineView?.visibility = View.GONE
        errorView?.visibility = View.VISIBLE
        sliderView?.visibility = View.GONE
    }

    private fun updateRestoreButton() {
        buttonRestore?.isEnabled = viewModel?.canRestore == true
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
