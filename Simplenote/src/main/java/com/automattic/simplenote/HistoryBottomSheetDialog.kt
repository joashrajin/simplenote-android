package com.automattic.simplenote

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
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
    private var fragment: Fragment? = null
    private var listener: HistorySheetListener? = null
    private var isWithoutEditor: Boolean = false
    private var noteRevisionsList: ArrayList<Note>? = null
    private var note: Note? = null
    private var historySeekBar: SeekBar? = null
    private var historyDate: TextView? = null
    private var buttonRestore: View? = null
    private var errorText: View? = null
    private var loadingView: View? = null
    private var progressBar: View? = null
    private var sliderView: View? = null
    private var didTapButton: Boolean = false
    private var revisionsRequestGeneration: Long = 0L

    val isHistoryLoaded: Boolean
        get() = dialog?.isShowing == true && sliderView?.visibility == View.VISIBLE

    constructor(fragment: Fragment, listener: HistorySheetListener) : this() {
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
        progressBar = history.findViewById(R.id.history_progress_bar)
        errorText = history.findViewById(R.id.history_error_text)
        loadingView = history.findViewById(R.id.history_loading_view)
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

        history.findViewById<View>(R.id.cancel_history_button).setOnClickListener {
            didTapButton = true
            listener?.onHistoryCancelClicked()
        }

        buttonRestore = history.findViewById<View>(R.id.restore_history_button).apply {
            setOnClickListener { v ->
                HapticFeedbackUtils.performConfirm(v)
                didTapButton = true
                listener?.onHistoryRestoreClicked()
            }
        }

        dialog?.let { currentDialog ->
            currentDialog.setOnDismissListener {
                revisionsRequestGeneration++
                noteRevisionsList = null
                note = null
                listener?.onHistoryDismissed()
            }

            // Set peek height to full height of view (i.e. set STATE_EXPANDED) to avoid buttons
            // being off screen when bottom sheet is shown.
            currentDialog.setOnShowListener { dialogInterface ->
                val behavior: BottomSheetBehavior<FrameLayout> = (dialogInterface as BottomSheetDialog).behavior
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }

            currentDialog.setContentView(history)
        }

        return super.onCreateView(inflater, container, savedInstanceState)
    }

    fun show(manager: FragmentManager, note: Note) {
        if (fragment?.isAdded == true) {
            this.note = note
            noteRevisionsList = null
            didTapButton = false
            showNow(manager, TAG)
            setProgressBar()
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
            setProgressBar()
        }
    }

    fun beginRevisionsRequest(): Long {
        noteRevisionsList = null
        return ++revisionsRequestGeneration
    }

    fun onRevisionsResult(requestGeneration: Long, result: RevisionsResult) {
        if (requestGeneration != revisionsRequestGeneration) {
            return
        }

        if (result is RevisionsResult.Success) {
            if (fragment?.isAdded != true || note == null) {
                return
            }

            // Copy into an array list, to work better with the 0-index based seekbar
            noteRevisionsList = ArrayList(result.revisions)
            updateProgressBar()
        } else {
            if (fragment?.isAdded != true) {
                return
            }

            val currentDialog = dialog
            val progress = progressBar
            val error = errorText
            if (currentDialog == null || !currentDialog.isShowing || progress == null || error == null) {
                return
            }

            progress.visibility = View.GONE
            error.visibility = View.VISIBLE
        }
    }

    private fun setProgressBar() {
        val totalRevs = noteRevisionsList?.size ?: 0

        if (totalRevs > 0) {
            historySeekBar?.max = totalRevs
            historySeekBar?.progress = totalRevs
            historyDate?.text = DateTimeUtils.getDateTextString(requireContext(), note?.modificationDate)
            loadingView?.visibility = View.GONE
            sliderView?.visibility = View.VISIBLE
        } else {
            loadingView?.visibility = View.VISIBLE
            sliderView?.visibility = View.INVISIBLE
        }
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
    }
}
