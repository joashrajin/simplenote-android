package com.automattic.simplenote

import android.content.DialogInterface
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.compose.InfoReference
import com.automattic.simplenote.compose.InfoSheet
import com.automattic.simplenote.compose.InfoSheetState
import com.automattic.simplenote.compose.SimplenoteTheme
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

    private var sheetState by mutableStateOf(InfoSheetState())
    private var viewModel: InfoBottomSheetViewModel? = null
    private var noteKey: String? = null
    private var referenceRequest: Long = NO_REQUEST

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        // The inflater's context carries the sheet's theme, which the fragment's own does not.
        val infoView = ComposeView(inflater.context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                SimplenoteTheme {
                    InfoSheet(state = sheetState, onReference = ::openReference)
                }
            }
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
            sheetState = sheetState.copy(synced = null)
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
        sheetState = sheetState.copy(
            characters = arguments.getString(ARG_CHARACTER_COUNT).orEmpty(),
            words = arguments.getString(ARG_WORD_COUNT).orEmpty(),
            created = DateTimeUtils.getDateTextString(context, calendarFromMillis(arguments.getLong(ARG_CREATED))),
            modified = DateTimeUtils.getDateTextString(context, calendarFromMillis(arguments.getLong(ARG_MODIFIED))),
        )
    }

    override fun onDismiss(dialog: DialogInterface) {
        stopReferenceLoad()
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        stopReferenceLoad()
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
        sheetState = sheetState.copy(
            references = referenceList.map { reference ->
                InfoReference(
                    key = reference.key,
                    title = reference.title,
                    summary = resources.getQuantityString(
                        R.plurals.references_count,
                        reference.count,
                        reference.count,
                        DateTimeUtils.getDateTextNumeric(reference.date),
                    ),
                )
            },
        )
    }

    private fun hideReferences() {
        sheetState = sheetState.copy(references = emptyList())
    }

    private fun openReference(key: String) {
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.INTERNOTE_LINK_TAPPED,
            AnalyticsTracker.CATEGORY_LINK,
            "internote_link_tapped_info",
        )
        val hostActivity = requireActivity()
        dismiss()
        SimplenoteLinkify.openNote(hostActivity, key)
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
        sheetState = sheetState.copy(synced = text)
    }

    private fun calendarFromMillis(millis: Long): Calendar =
        Calendar.getInstance().apply {
            timeInMillis = millis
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
