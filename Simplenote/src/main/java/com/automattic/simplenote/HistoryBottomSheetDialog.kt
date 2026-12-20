package com.automattic.simplenote

import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Observer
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
 * Shows a note's earlier versions in its editor, which holds the preview and is never saved from it. The system can
 * rebuild the sheet without the editor that opened it: from saved state after the process was killed, or as the
 * retained instance after a configuration change the activity does not handle, such as dark mode. Such a sheet
 * closes itself without a dialog and without calling any editor, and the new editor shows the stored note.
 */
class HistoryBottomSheetDialog() : BottomSheetDialogBase() {
    private val historyStateObserver = Observer<HistoryUiState> { state -> onHistoryStateChanged(state) }

    private var fragment: Fragment? = null
    private var listener: HistorySheetListener? = null
    private var viewModelProvider: (() -> HistoryBottomSheetViewModel)? = null
    private var viewModel: HistoryBottomSheetViewModel? = null
    private var isWithoutEditor: Boolean = false
    private var noteRevisionsList: ArrayList<Note>? = null
    private var note: Note? = null
    private var noteVersion: Int = 0
    private var historySeekBar: SeekBar? = null
    private var historyDate: TextView? = null
    private var buttonRestore: View? = null
    private var loadingView: View? = null
    private var emptyView: View? = null
    private var offlineView: View? = null
    private var errorView: View? = null
    private var sliderView: View? = null
    private var didTapButton: Boolean = false
    private var dismissedProgrammatically: Boolean = false
    private var isDestroyingView: Boolean = false
    private var revisionsRequestGeneration: Long = 0L
    private var activeViewModelRequestId: Long = NO_REQUEST

    val isHistoryLoaded: Boolean
        get() = dialog?.isShowing == true && sliderView?.visibility == View.VISIBLE

    @JvmOverloads
    constructor(
        fragment: Fragment,
        listener: HistorySheetListener,
        viewModelProvider: (() -> HistoryBottomSheetViewModel)? = null,
    ) : this() {
        this.fragment = fragment
        this.listener = listener
        this.viewModelProvider = viewModelProvider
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

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        val editor = fragment
        if (isWithoutEditor || editor == null) {
            return null
        }
        @SuppressLint("InflateParams")
        val history = LayoutInflater.from(editor.requireContext()).inflate(R.layout.bottom_sheet_history, null, false)
        historyDate = history.findViewById(R.id.history_date)
        historySeekBar = history.findViewById(R.id.seek_bar)
        loadingView = history.findViewById(R.id.history_loading_view)
        emptyView = history.findViewById(R.id.history_empty_view)
        offlineView = history.findViewById(R.id.history_offline_view)
        errorView = history.findViewById(R.id.history_error_view)
        sliderView = history.findViewById(R.id.history_slider_view)

        historySeekBar?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                val revisions = noteRevisionsList
                if (revisions == null || dialog?.isShowing == false) {
                    return
                }

                if (fromUser) {
                    HapticFeedbackUtils.performClockTick(seekBar)
                }

                var noteDate: Calendar? = null
                val currentNote = note
                if (progress == revisions.size && currentNote != null) {
                    listener?.onHistoryUpdateNote(currentNote.content)
                    noteDate = currentNote.modificationDate
                    buttonRestore?.isEnabled = false
                } else if (progress < revisions.size) {
                    val revisedNote = revisions[progress]
                    noteDate = revisedNote.modificationDate
                    listener?.onHistoryUpdateNote(revisedNote.content)
                    buttonRestore?.isEnabled = true
                }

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
            didTapButton = true
            listener?.onHistoryCancelClicked()
        }
        history.findViewById<View>(R.id.cancel_history_button).setOnClickListener(closeClickListener)
        history.findViewById<View>(R.id.history_loading_close_button).setOnClickListener(closeClickListener)
        history.findViewById<View>(R.id.history_empty_close_button).setOnClickListener(closeClickListener)
        history.findViewById<View>(R.id.history_offline_close_button).setOnClickListener(closeClickListener)
        history.findViewById<View>(R.id.history_error_close_button).setOnClickListener(closeClickListener)

        val retryClickListener = View.OnClickListener {
            retryHistoryLoad()
        }
        history.findViewById<View>(R.id.history_offline_retry_button).setOnClickListener(retryClickListener)
        history.findViewById<View>(R.id.history_error_retry_button).setOnClickListener(retryClickListener)

        buttonRestore = history.findViewById<View>(R.id.restore_history_button).apply {
            setOnClickListener { v ->
                HapticFeedbackUtils.performConfirm(v)
                didTapButton = true
                listener?.onHistoryRestoreClicked()
            }
        }

        // Set peek height to full height of view (i.e. set STATE_EXPANDED) to avoid buttons
        // being off screen when bottom sheet is shown.
        dialog?.setOnShowListener { dialogInterface ->
            val behavior: BottomSheetBehavior<FrameLayout> = (dialogInterface as BottomSheetDialog).behavior
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
        }

        return history
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val vm = viewModelProvider?.invoke()
            ?: ViewModelProvider(requireActivity())[HistoryBottomSheetViewModel::class.java]
        viewModel = vm

        val currentNote = note
        if (currentNote != null) {
            activeViewModelRequestId = vm.loadHistory(
                currentNote.simperiumKey,
                maxOf(currentNote.version, noteVersion)
            )
        }
        vm.uiState.observe(viewLifecycleOwner, historyStateObserver)
    }

    override fun dismiss() {
        dismissedProgrammatically = true
        super.dismiss()
    }

    override fun dismissAllowingStateLoss() {
        dismissedProgrammatically = true
        super.dismissAllowingStateLoss()
    }

    override fun onDismiss(dialog: DialogInterface) {
        val shouldNotifyDismiss = !dismissedProgrammatically &&
            !isDestroyingView &&
            (note != null || activeViewModelRequestId != NO_REQUEST)
        dismissedProgrammatically = false
        stopHistoryLoad()
        revisionsRequestGeneration++
        noteRevisionsList = null
        note = null
        noteVersion = 0
        super.onDismiss(dialog)
        if (shouldNotifyDismiss) {
            listener?.onHistoryDismissed()
        }
    }

    override fun onDestroyView() {
        isDestroyingView = true
        try {
            stopHistoryLoad()
            historySeekBar = null
            historyDate = null
            buttonRestore = null
            loadingView = null
            emptyView = null
            offlineView = null
            errorView = null
            sliderView = null
            super.onDestroyView()
        } finally {
            isDestroyingView = false
        }
    }

    @JvmOverloads
    fun show(manager: FragmentManager, note: Note, noteVersion: Int = note.version) {
        if (fragment?.isAdded == true) {
            this.note = note
            this.noteVersion = maxOf(note.version, noteVersion)
            noteRevisionsList = null
            didTapButton = false
            dismissedProgrammatically = false
            showNow(manager, TAG)
            listener?.onHistoryShown()
        }
    }

    fun didTapOnButton(): Boolean = didTapButton

    /**
     * A newer copy of the note synced while the sheet is open. It becomes the newest slider position, and the
     * editor shows it when the slider is there or the revisions have not loaded. An older revision stays in view.
     */
    fun onNoteUpdated(updatedNote: Note) {
        // Not the dialog's isShowing, which is false while the host is stopped and the sheet still open.
        if (!isAdded || note == null) {
            return
        }

        note = updatedNote
        noteVersion = maxOf(noteVersion, updatedNote.version)
        val revisions = noteRevisionsList

        if (revisions == null) {
            listener?.onHistoryUpdateNote(updatedNote.content)
        } else if (historySeekBar?.progress == revisions.size) {
            listener?.onHistoryUpdateNote(updatedNote.content)
            historyDate?.text = DateTimeUtils.getDateTextString(requireContext(), updatedNote.modificationDate)
        }
    }

    fun updateProgressBar() {
        if (dialog?.isShowing == true) {
            val revisions = noteRevisionsList
            if (revisions != null && revisions.isNotEmpty()) {
                renderLoaded(revisions)
            } else if (revisions != null) {
                renderEmpty()
            } else {
                renderLoading()
            }
        }
    }

    fun beginRevisionsRequest(): Long {
        if (activeViewModelRequestId != NO_REQUEST) {
            viewModel?.cancel(activeViewModelRequestId)
            activeViewModelRequestId = NO_REQUEST
        }
        noteRevisionsList = null
        renderLoading()
        return ++revisionsRequestGeneration
    }

    fun onRevisionsResult(requestGeneration: Long, result: RevisionsResult) {
        if (requestGeneration != revisionsRequestGeneration) {
            return
        }

        if (fragment?.isAdded != true) {
            return
        }

        when (result) {
            is RevisionsResult.Success -> {
                if (note == null) {
                    return
                }
                // Copy into an array list, to work better with the 0-index based seekbar
                noteRevisionsList = ArrayList(result.revisions)
                if (result.revisions.isEmpty()) {
                    if (dialog?.isShowing == true) {
                        renderEmpty()
                    }
                } else {
                    updateProgressBar()
                }
            }
            RevisionsResult.Failure,
            RevisionsResult.Timeout -> {
                if (dialog?.isShowing == true) {
                    renderError()
                }
            }
        }
    }

    private fun retryHistoryLoad() {
        val currentNote = note ?: return
        val vm = viewModel ?: return
        noteRevisionsList = null
        revisionsRequestGeneration++
        vm.uiState.removeObserver(historyStateObserver)
        activeViewModelRequestId = vm.loadHistory(
            currentNote.simperiumKey,
            maxOf(currentNote.version, noteVersion)
        )
        vm.uiState.observe(viewLifecycleOwner, historyStateObserver)
    }

    private fun onHistoryStateChanged(state: HistoryUiState) {
        val currentNote = note ?: return
        when (state) {
            HistoryUiState.Idle -> Unit
            is HistoryUiState.Loading -> {
                if (isCurrentRequest(state.requestId, state.noteKey, currentNote)) {
                    noteRevisionsList = null
                    renderLoading()
                }
            }
            is HistoryUiState.Loaded -> {
                if (isCurrentRequest(state.requestId, state.noteKey, currentNote)) {
                    noteRevisionsList = ArrayList(state.revisions)
                    renderLoaded(state.revisions)
                }
            }
            is HistoryUiState.Empty -> {
                if (isCurrentRequest(state.requestId, state.noteKey, currentNote)) {
                    noteRevisionsList = ArrayList()
                    renderEmpty()
                }
            }
            is HistoryUiState.Offline -> {
                if (isCurrentRequest(state.requestId, state.noteKey, currentNote)) {
                    noteRevisionsList = null
                    renderOffline()
                }
            }
            is HistoryUiState.Error -> {
                if (isCurrentRequest(state.requestId, state.noteKey, currentNote)) {
                    noteRevisionsList = null
                    renderError()
                }
            }
        }
    }

    private fun isCurrentRequest(requestId: Long, noteKey: String, currentNote: Note): Boolean =
        requestId == activeViewModelRequestId && noteKey == currentNote.simperiumKey

    private fun renderLoading() {
        loadingView?.visibility = View.VISIBLE
        emptyView?.visibility = View.GONE
        offlineView?.visibility = View.GONE
        errorView?.visibility = View.GONE
        sliderView?.visibility = View.GONE
    }

    private fun renderLoaded(revisions: List<Note>) {
        val totalRevs = revisions.size
        historySeekBar?.max = totalRevs
        historySeekBar?.progress = totalRevs
        buttonRestore?.isEnabled = false
        val dateContext = context ?: return
        historyDate?.text = DateTimeUtils.getDateTextString(dateContext, note?.modificationDate)
        historyDate?.visibility = View.VISIBLE
        loadingView?.visibility = View.GONE
        emptyView?.visibility = View.GONE
        offlineView?.visibility = View.GONE
        errorView?.visibility = View.GONE
        sliderView?.visibility = View.VISIBLE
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

    private fun stopHistoryLoad() {
        viewModel?.let { vm ->
            vm.uiState.removeObserver(historyStateObserver)
            if (activeViewModelRequestId != NO_REQUEST) {
                vm.cancel(activeViewModelRequestId)
            }
        }
        activeViewModelRequestId = NO_REQUEST
    }

    interface HistorySheetListener {
        fun onHistoryShown()
        fun onHistoryCancelClicked()
        fun onHistoryDismissed()
        fun onHistoryRestoreClicked()
        fun onHistoryUpdateNote(content: String)
    }

    companion object {
        @JvmField
        val TAG: String = HistoryBottomSheetDialog::class.java.simpleName

        private const val NO_REQUEST = 0L
    }
}
