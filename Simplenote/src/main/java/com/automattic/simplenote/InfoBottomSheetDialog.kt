package com.automattic.simplenote

import android.annotation.SuppressLint
import android.content.DialogInterface
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NoteSyncState
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SyncStatusRepository
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.NoteUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.viewmodels.InfoBottomSheetViewModel
import com.automattic.simplenote.viewmodels.ReferenceState
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Calendar
import javax.inject.Inject

@AndroidEntryPoint
class InfoBottomSheetDialog : BottomSheetDialogBase() {
    @Inject
    lateinit var noteSyncTimes: SyncTimes<Note>

    @Inject
    lateinit var syncStatusRepository: SyncStatusRepository

    @Inject
    lateinit var notesRepository: NotesRepository

    private val referenceObserver = Observer<ReferenceState> { state -> onReferenceStateChanged(state) }

    private var dateTimeSyncedLayout: LinearLayout? = null
    private var referencesLayout: LinearLayout? = null
    private var references: RecyclerView? = null
    private var countCharacters: TextView? = null
    private var countWords: TextView? = null
    private var dateTimeCreated: TextView? = null
    private var dateTimeModified: TextView? = null
    private var dateTimeSynced: TextView? = null
    private var viewModel: InfoBottomSheetViewModel? = null
    private var noteKey: String? = null
    private var referenceRequest: Long = NO_REQUEST

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        @SuppressLint("InflateParams")
        val infoView = inflater.inflate(R.layout.bottom_sheet_info, null, false)
        countCharacters = infoView.findViewById(R.id.count_characters)
        countWords = infoView.findViewById(R.id.count_words)
        dateTimeCreated = infoView.findViewById(R.id.date_time_created)
        dateTimeModified = infoView.findViewById(R.id.date_time_modified)
        dateTimeSynced = infoView.findViewById(R.id.date_time_synced)
        dateTimeSyncedLayout = infoView.findViewById(R.id.date_time_synced_layout)
        referencesLayout = infoView.findViewById(R.id.references_layout)
        references = infoView.findViewById<RecyclerView>(R.id.references).apply {
            layoutManager = LinearLayoutManager(requireContext())
        }

        dialog?.setOnShowListener { dialogInterface ->
            val behavior: BottomSheetBehavior<FrameLayout> = (dialogInterface as BottomSheetDialog).behavior
            behavior.peekHeight = DisplayUtils.getDisplayPixelSize(requireContext()).y / 2
            behavior.state = BottomSheetBehavior.STATE_COLLAPSED
            behavior.skipCollapsed = true
        }

        return infoView
    }

    override fun onStart() {
        super.onStart()

        // From API 35 the sheet window is edge to edge, so the half-height peek would run under the navigation
        // bar. Ending the sheet area above the bar, and consuming that inset, keeps every visible row clear.
        val sheetDialog = dialog ?: return
        sheetDialog.findViewById<View>(com.google.android.material.R.id.container)?.let { container ->
            ViewCompat.setOnApplyWindowInsetsListener(container) { view, windowInsets ->
                // Before API 35 applyToSheet paints the bar and Material fits the sheet window to the bars.
                if (view.fitsSystemWindows) {
                    return@setOnApplyWindowInsetsListener ViewCompat.onApplyWindowInsets(view, windowInsets)
                }
                val navigationBar = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, navigationBar)
                windowInsets.inset(0, 0, 0, navigationBar)
            }
            // Paint the strip under the bar in the sheet colour, as applyToSheet paints the bar before API 35.
            val surface = ThemeUtils.getColorFromAttribute(sheetDialog.context, R.attr.colorSurfaceContainerLow)
            container.background = object : ColorDrawable(surface) {
                override fun draw(canvas: Canvas) {
                    val save = canvas.save()
                    canvas.clipRect(
                        bounds.left,
                        bounds.bottom - container.paddingBottom,
                        bounds.right,
                        bounds.bottom
                    )
                    super.draw(canvas)
                    canvas.restoreToCount(save)
                }
            }
            ViewCompat.requestApplyInsets(container)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val arguments = requireArguments()
        val key = arguments.getString(ARG_NOTE_KEY).orEmpty()
        noteKey = key
        showNoteDetails()

        // The last sync time is only the truth once the stored note is known to match the server's copy.
        if (syncStatusRepository.isNoteSynced(key)) {
            dateTimeSyncedLayout?.visibility = View.GONE
        } else {
            renderSyncStatus(
                NoteSyncState(
                    noteKey = key,
                    isSynced = false,
                    lastSyncTime = noteSyncTimes.getLastSyncTime(key),
                    isOnline = syncStatusRepository.syncState.value.isOnline,
                ),
            )
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                syncStatusRepository.observeNoteSyncState(key).collectLatest { state ->
                    val isRefused = state.isSyncExpected && state.isSynced &&
                        notesRepository.getStoredNote(key)?.differsFromServer() == true
                    renderSyncStatus(if (isRefused) state.copy(isSynced = false) else state)
                }
            }
        }

        val vm = ViewModelProvider(requireActivity())[InfoBottomSheetViewModel::class.java]
        viewModel = vm
        referenceRequest = vm.loadReferences(key)
        vm.referenceState.observe(viewLifecycleOwner, referenceObserver)
    }

    fun show(manager: FragmentManager, note: Note) {
        arguments = Bundle().apply {
            putString(ARG_NOTE_KEY, note.simperiumKey)
            putNoteDetails(note)
        }
        showNow(manager, TAG)
    }

    val shownNoteKey: String?
        get() = arguments?.getString(ARG_NOTE_KEY)

    /** Shows the note as it is now. Ignored for any other note than the sheet's. */
    fun update(note: Note) {
        if (note.simperiumKey != shownNoteKey) {
            return
        }

        arguments?.putNoteDetails(note)
        showNoteDetails()
    }

    private fun Bundle.putNoteDetails(note: Note) {
        putString(ARG_CHARACTER_COUNT, NoteUtils.getCharactersCount(note.content))
        putString(ARG_WORD_COUNT, NoteUtils.getWordCount(note.content))
        putLong(ARG_CREATED, note.creationDate.timeInMillis)
        putLong(ARG_MODIFIED, note.modificationDate.timeInMillis)
    }

    private fun showNoteDetails() {
        val context = context ?: return
        val arguments = requireArguments()
        countCharacters?.text = arguments.getString(ARG_CHARACTER_COUNT)
        countWords?.text = arguments.getString(ARG_WORD_COUNT)
        dateTimeCreated?.text = DateTimeUtils.getDateTextString(
            context,
            calendarFromMillis(arguments.getLong(ARG_CREATED)),
        )
        dateTimeModified?.text = DateTimeUtils.getDateTextString(
            context,
            calendarFromMillis(arguments.getLong(ARG_MODIFIED)),
        )
    }

    override fun onDismiss(dialog: DialogInterface) {
        stopReferenceLoad()
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        stopReferenceLoad()
        dateTimeSyncedLayout = null
        referencesLayout = null
        references = null
        countCharacters = null
        countWords = null
        dateTimeCreated = null
        dateTimeModified = null
        dateTimeSynced = null
        super.onDestroyView()
    }

    private fun onReferenceStateChanged(state: ReferenceState) {
        when (state) {
            is ReferenceState.Loaded -> {
                if (isCurrentRequest(state.requestId, state.noteKey)) {
                    showReferences(state.references)
                }
            }
            is ReferenceState.Loading -> {
                if (isCurrentRequest(state.requestId, state.noteKey)) {
                    hideReferences()
                }
            }
            is ReferenceState.Error -> {
                if (isCurrentRequest(state.requestId, state.noteKey)) {
                    hideReferences()
                }
            }
            ReferenceState.Idle -> Unit
        }
    }

    private fun showReferences(referenceList: List<NoteReference>) {
        if (referenceList.isNotEmpty()) {
            referencesLayout?.visibility = View.VISIBLE
            references?.adapter = ReferenceAdapter(referenceList)
        } else {
            hideReferences()
        }
    }

    private fun hideReferences() {
        referencesLayout?.visibility = View.GONE
        references?.adapter = null
    }

    private fun stopReferenceLoad() {
        viewModel?.let { vm ->
            vm.referenceState.removeObserver(referenceObserver)
            if (referenceRequest != NO_REQUEST) {
                vm.cancelReferences(referenceRequest)
            }
        }
        referenceRequest = NO_REQUEST
        noteKey = null
    }

    private fun isCurrentRequest(requestId: Long, noteKey: String): Boolean =
        requestId == referenceRequest && noteKey == this.noteKey

    private fun renderSyncStatus(state: NoteSyncState) {
        val context = context ?: return
        val text = when {
            !state.isSynced && !state.isOnline -> getString(R.string.sync_status_offline_pending)
            !state.isSynced -> getString(R.string.sync_status_pending)
            else -> state.lastSyncTime?.let { DateTimeUtils.getDateTextString(context, it) }
        }
        dateTimeSynced?.text = text
        dateTimeSyncedLayout?.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun calendarFromMillis(millis: Long): Calendar =
        Calendar.getInstance().apply {
            timeInMillis = millis
        }

    private inner class ReferenceAdapter(
        references: List<NoteReference>,
    ) : RecyclerView.Adapter<ReferenceAdapter.ViewHolder>() {
        private val items: List<NoteReference> = ArrayList(references)

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val reference = items[position]
            holder.title.text = reference.title
            holder.subtitle.text = resources.getQuantityString(
                R.plurals.references_count,
                reference.count,
                reference.count,
                DateTimeUtils.getDateTextNumeric(reference.date),
            )
            holder.itemView.setOnClickListener {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.INTERNOTE_LINK_TAPPED,
                    AnalyticsTracker.CATEGORY_LINK,
                    "internote_link_tapped_info",
                )
                val hostActivity = requireActivity()
                dismiss()
                SimplenoteLinkify.openNote(hostActivity, reference.key)
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
            ViewHolder(
                LayoutInflater.from(requireContext()).inflate(R.layout.reference_list_row, parent, false),
            )

        private inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val title: TextView = itemView.findViewById(R.id.reference_title)
            val subtitle: TextView = itemView.findViewById(R.id.reference_subtitle)
        }
    }

    companion object {
        @JvmField
        val TAG: String = InfoBottomSheetDialog::class.java.simpleName

        private const val ARG_CHARACTER_COUNT = "character_count"
        private const val ARG_CREATED = "created"
        private const val ARG_MODIFIED = "modified"
        private const val ARG_NOTE_KEY = "note_key"
        private const val ARG_WORD_COUNT = "word_count"
        private const val NO_REQUEST = 0L
    }
}
