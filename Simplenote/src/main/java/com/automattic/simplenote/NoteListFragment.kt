package com.automattic.simplenote

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ActionMode
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.models.Suggestion
import com.automattic.simplenote.repositories.SyncStatusRepository
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.DrawableUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.viewmodels.NoteListUpdate
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.automattic.simplenote.viewmodels.SuggestionsUpdate
import com.automattic.simplenote.widgets.RobotoRegularTextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Collections
import javax.inject.Inject

/**
 * A list fragment representing a list of Notes. This fragment also supports
 * tablet devices by allowing list items to be given an 'activated' state upon
 * selection. This helps indicate which item is currently being viewed in a
 * [NoteEditorFragment].
 *
 * Activities containing this fragment MUST implement the [Callbacks] interface.
 */
@AndroidEntryPoint
class NoteListFragment : Fragment(), ActionMode.Callback, NoteListAdapter.Listener {
    @Inject
    lateinit var notesBucket: Bucket<Note>

    @Inject
    lateinit var syncStatusRepository: SyncStatusRepository

    internal lateinit var mNotesAdapter: NoteListAdapter
    private var actionMode: ActionMode? = null
    var rootView: View? = null
        private set
    private var emptyView: LinearLayout? = null
    private var emptyViewButton: RobotoRegularTextView? = null
    private var emptyViewImage: ImageView? = null
    private var emptyViewText: TextView? = null
    private var dividerLine: View? = null
    private var floatingActionButton: FloatingActionButton? = null
    private var isCondensedNoteList = false
    private var activateOnItemClickEnabled = false
    private var longClickable = true
    private var pendingSelectFirstNote = false
    private var list: RecyclerView? = null
    private lateinit var suggestionList: RecyclerView
    private lateinit var suggestionLayout: RelativeLayout
    private var activatedNoteId: String? = null
    private var pendingSelectedNoteId: String? = null
    private lateinit var suggestionAdapter: SuggestionAdapter
    private lateinit var mViewModel: NoteListViewModel
    private var currentItems: List<NoteListItem> = emptyList()
    private var markedNoteKeys: Set<String> = emptySet()
    private var currentRequest: NoteSearchRequest? = null
    private var shownRequest: NoteSearchRequest? = null

    // The note a link asked for while the list to show it in was still being read.
    private var noteToShow: String? = null

    // The selected tag under its new name, until its list comes.
    private var renamedTag: NoteFilter? = null
    private val selectedKeys = linkedSetOf<String>()

    /**
     * The search string the delivered snapshot was built against, never the live query text.
     */
    private var renderedSearchSnapshot: String? = null
    private var titleFontSize = 0
    private var previewFontSize = 0
    private var sortOrder = 0
    private var callbacks: Callbacks = defaultCallbacks

    override fun onNoteClick(item: NoteListItem, position: Int) {
        if (!isAdded) {
            return
        }

        if (actionMode != null) {
            toggleNoteSelection(item.simperiumKey)
            return
        }

        if (activateOnItemClickEnabled) {
            activatedNoteId = item.simperiumKey
            submitAdapterRows()
        }

        callbacks.onNoteSelected(
            item.simperiumKey,
            item.matchOffsets,
            item.isMarkdownEnabled,
            item.isPreviewEnabled,
        )
    }

    override fun onNoteLongClick(item: NoteListItem, position: Int): Boolean {
        if (!isAdded || !longClickable) {
            return false
        }

        if (actionMode == null) {
            selectedKeys.clear()
            selectedKeys.add(item.simperiumKey)
            actionMode = requireActivity().startActionMode(this)
            if (actionMode == null) {
                selectedKeys.clear()
                return false
            }
            updateActionModeTitle()
            submitAdapterRows()
            return true
        }

        toggleNoteSelection(item.simperiumKey)
        return true
    }

    override fun onNoteSecondaryClick(view: View, item: NoteListItem, position: Int) {
        showPopupMenuAtPosition(view, item)
    }

    private fun toggleNoteSelection(simperiumKey: String) {
        if (!selectedKeys.remove(simperiumKey)) {
            selectedKeys.add(simperiumKey)
        }

        if (selectedKeys.isEmpty()) {
            actionMode?.finish()
            return
        }

        updateActionModeTitle()
        submitAdapterRows()
    }

    private fun updateActionModeTitle() {
        val mode = actionMode
        if (mode == null || !isAdded) {
            return
        }

        val checkedCount = selectedKeys.size
        if (checkedCount == 0) {
            mode.setTitle("")
        } else {
            mode.setTitle(
                resources.getQuantityString(R.plurals.selected_notes, checkedCount, checkedCount),
            )
        }

        mode.invalidate()
    }

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        callbacks.onActionModeCreated()
        mode.menuInflater.inflate(R.menu.bulk_edit, menu)
        actionMode = mode
        configureBulkEditMenu(menu)
        updateActionModeTitle()
        return true
    }

    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
        configureBulkEditMenu(menu)
        return true
    }

    // The selected notes decide, as a search in Trash lists notes that are not in it. The tag, only with none selected.
    private fun isRestoreOffered(): Boolean {
        if (selectedKeys.isNotEmpty()) {
            return isWholeSelectionTrashed()
        }
        val activity = getActivity()
        return activity is NotesActivity && activity.selectedTag.id == TagsAdapter.TRASH_ID.toLong()
    }

    private fun configureBulkEditMenu(menu: Menu) {
        val restores = isRestoreOffered()
        val holdsTrashed = restores || currentItems.any { it.simperiumKey in selectedKeys && it.isDeleted }
        menu.findItem(R.id.menu_link)?.isVisible = !holdsTrashed
        menu.findItem(R.id.menu_pin)?.isVisible = !holdsTrashed
        menu.findItem(R.id.menu_trash)?.apply {
            isVisible = true
            setTitle(if (restores) R.string.restore else R.string.trash)
            setIcon(if (restores) R.drawable.ic_restore_24dp else R.drawable.ic_trash_24dp)
        }
        menu.findItem(R.id.menu_delete)?.isVisible = isWholeSelectionTrashed()
        DrawableUtils.tintMenuWithAttribute(requireActivity(), menu, R.attr.colorPrimary)
    }

    private fun isWholeSelectionTrashed(): Boolean {
        val selected = currentItems.filter { it.simperiumKey in selectedKeys }
        return selected.isNotEmpty() && selected.all { it.isDeleted }
    }

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        if (selectedKeys.isNotEmpty()) {
            when (item.itemId) {
                R.id.menu_link -> {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.INTERNOTE_LINK_COPIED,
                        AnalyticsTracker.CATEGORY_LINK,
                        "internote_link_copied_list",
                    )
                    copyInternalLinkWithFeedback(requireContext(), selectedNoteLinks())
                    mode.finish()
                    return true
                }

                R.id.menu_trash -> {
                    trashSelectedNotes()
                    return true
                }

                R.id.menu_delete -> {
                    showDialogDeleteSelectedPermanently(selectedKeys.toList())
                    return true
                }

                R.id.menu_pin -> {
                    pinSelectedNotes()
                    return true
                }
            }
        }

        return false
    }

    private fun pinSelectedNotes() {
        val notesToPin = mutableListOf<String>()
        val notesToUnpin = mutableListOf<String>()

        for (note in currentItems) {
            if (selectedKeys.contains(note.simperiumKey)) {
                if (note.isPinned) {
                    notesToUnpin.add(note.simperiumKey)
                } else {
                    notesToPin.add(note.simperiumKey)
                }
            }
        }

        mViewModel.pinNotes(notesToPin, notesToUnpin) {
            actionMode?.finish()
            refreshList()
        }
    }

    private fun trashSelectedNotes() {
        val notesToTrash = mutableListOf<String>()
        val notesToRestore = mutableListOf<String>()
        val deletedNoteIds = mutableListOf<String>()
        val restores = isWholeSelectionTrashed()

        for (note in currentItems) {
            // A selection with a note outside the Trash says "Trash", which must not restore the others.
            if (selectedKeys.contains(note.simperiumKey) && note.isDeleted == restores) {
                deletedNoteIds.add(note.simperiumKey)
                if (restores) {
                    notesToRestore.add(note.simperiumKey)
                } else {
                    notesToTrash.add(note.simperiumKey)
                }
            }
        }

        mViewModel.trashNotes(notesToTrash, notesToRestore) {
            val activity = getActivity()
            if (activity is NotesActivity && notesToTrash.isNotEmpty()) {
                activity.showUndoBarWithNoteIds(notesToTrash)
            }

            if (!isDetached && isAdded) {
                updateSelectionAfterTrashAction(deletedNoteIds)
                actionMode?.finish()
                refreshList()
            }
        }
    }

    private fun showDialogDeleteSelectedPermanently(noteIds: List<String>) {
        if (noteIds.isEmpty() || !isAdded) {
            return
        }

        val message = if (noteIds.size == 1) {
            getString(R.string.delete_dialog_message)
        } else {
            resources.getQuantityString(R.plurals.delete_notes_dialog_message, noteIds.size, noteIds.size)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.delete_dialog_title)
            .setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> deletePermanently(noteIds) }
            .show()
    }

    private fun deletePermanently(noteIds: List<String>) {
        // As for a single note, the two-pane editor leaves the open note before the delete's own refreshes.
        val openNote = activatedNoteId
        val removesOpenNote = openNote != null && openNote in noteIds
        val noteToOpen = if (removesOpenNote) beginLocalRemoval(noteIds) else null
        val wasSelecting = actionMode != null
        actionMode?.finish()
        // Ending a selection empties the two-pane editor.
        if (wasSelecting && !removesOpenNote) {
            finishLocalRemoval(openNote)
        }
        mViewModel.permanentlyDeleteNotes(noteIds) {
            if (!isDetached && isAdded) {
                // The pane emptied before the delete; leave a note the user opened meanwhile.
                if (removesOpenNote && !hasSelection()) {
                    finishLocalRemoval(noteToOpen)
                }
                refreshList()
            }
        }
    }

    private fun copyInternalLinkWithFeedback(context: Context, link: String) {
        val rootView = view
        if (BrowserUtils.copyToClipboard(context, link)) {
            HapticFeedbackUtils.performConfirm(rootView)
            rootView?.let { Snackbar.make(it, R.string.link_copied, Snackbar.LENGTH_SHORT).show() }
        } else {
            HapticFeedbackUtils.performReject(rootView)
            rootView?.let { Snackbar.make(it, R.string.link_copied_failure, Snackbar.LENGTH_SHORT).show() }
        }
    }

    private fun selectedNoteLinks(): String {
        val links = StringBuilder()

        for (note in currentItems) {
            if (selectedKeys.contains(note.simperiumKey)) {
                links.append(SimplenoteLinkify.getNoteLinkWithTitle(note.title, note.simperiumKey))
                links.append("\n")
            }
        }

        return links.toString()
    }

    val selectedNotesPositions: List<Int>
        get() {
            if (selectedKeys.isNotEmpty()) {
                return positionsForKeys(selectedKeys)
            }
            val activated = activatedNoteId
            if (activated != null) {
                return positionsForKeys(listOf(activated))
            }
            return emptyList()
        }

    val selectedNoteKeys: Set<String>
        get() = Collections.unmodifiableSet(selectedKeys)

    val isInActionMode: Boolean
        get() = actionMode != null

    private fun positionsForKeys(keys: Collection<String>): List<Int> {
        val positions = mutableListOf<Int>()
        for (i in currentItems.indices) {
            if (keys.contains(currentItems[i].simperiumKey)) {
                positions.add(i)
            }
        }
        return positions
    }

    fun updateSelectionAfterTrashAction() {
        updateSelectionAfterTrashAction(
            if (selectedKeys.isNotEmpty()) {
                selectedKeys
            } else {
                activatedNoteId?.let { listOf(it) } ?: emptyList()
            }
        )
    }

    fun updateSelectionAfterTrashAction(trashedNoteIds: Collection<String>) {
        val activity = getActivity()
        if (activity == null || !DisplayUtils.isLargeScreenLandscape(activity)) {
            return
        }

        var deletedNotesPositions = positionsForKeys(trashedNoteIds)
        val activated = activatedNoteId
        if (deletedNotesPositions.isEmpty() && activated != null) {
            deletedNotesPositions = positionsForKeys(listOf(activated))
        }
        if (deletedNotesPositions.isEmpty()) {
            return
        }

        val firstDeletedNote = deletedNotesPositions[0]
        var positionToSelect = -1
        for (i in (firstDeletedNote + 1) until currentItems.size) {
            if (!deletedNotesPositions.contains(i)) {
                positionToSelect = i
                break
            }
        }
        if (positionToSelect == -1) {
            for (i in firstDeletedNote - 1 downTo 0) {
                if (!deletedNotesPositions.contains(i)) {
                    positionToSelect = i
                    break
                }
            }
        }

        selectInPlaceOfRemovedNote(if (positionToSelect != -1) currentItems[positionToSelect] else null)
    }

    /**
     * The user removes notes for good from here: Delete forever removes [removedKeys], Empty Trash every trashed
     * note. Simperium removes them one at a time, and the list refreshes in between. Clear the selection first,
     * so none of those refreshes takes the move for a note deleted elsewhere. Returns the note to open once the
     * removal is done: the next note after the open one that the list keeps, else the one before it, or null.
     */
    fun beginLocalRemoval(removedKeys: Collection<String>?): String? {
        val activated = activatedNoteId
        val removedPosition = currentItems.indexOfFirst { it.simperiumKey == activated }
        val noteToOpen = if (removedKeys == null || removedPosition < 0) {
            null
        } else {
            val keeps = { item: NoteListItem -> item.simperiumKey !in removedKeys }
            currentItems.subList(removedPosition + 1, currentItems.size).firstOrNull(keeps)
                ?: currentItems.subList(0, removedPosition).lastOrNull(keeps)
        }

        activatedNoteId = null
        pendingSelectedNoteId = null
        pendingSelectFirstNote = false
        submitAdapterRows()
        return noteToOpen?.simperiumKey
    }

    // True while the list has a note selected for the pane, or is about to select one.
    fun hasSelection(): Boolean = activatedNoteId != null || pendingSelectedNoteId != null || pendingSelectFirstNote

    // After [beginLocalRemoval]: opens the note it returned if the list still has it, else the placeholder.
    fun finishLocalRemoval(noteToOpen: String?) {
        val activity = getActivity()
        if (activity == null || !DisplayUtils.isLargeScreenLandscape(activity)) {
            return
        }

        selectInPlaceOfRemovedNote(currentItems.firstOrNull { it.simperiumKey == noteToOpen })
    }

    // Opens [noteToSelect] in the two-pane editor, or shows its placeholder when no note is left to open.
    private fun selectInPlaceOfRemovedNote(noteToSelect: NoteListItem?) {
        if (noteToSelect != null) {
            callbacks.onNoteSelected(
                noteToSelect.simperiumKey,
                null,
                noteToSelect.isMarkdownEnabled,
                noteToSelect.isPreviewEnabled,
            )
            pendingSelectedNoteId = noteToSelect.simperiumKey
        } else {
            activatedNoteId = null
            pendingSelectedNoteId = null
            (getActivity() as? NotesActivity)?.showDetailPlaceholder()
        }
    }

    /**
     * A refresh that is not a navigation selection keeps the pane's note, but the note may have left the list
     * because another device trashed or deleted it. Move the pane as a local trash does: to the next note the
     * list still has after it, else the one before it, else the placeholder. A note that left the list for any
     * other reason, e.g. a search that does not match it, stays in the pane. While the user types in the pane,
     * it shows the placeholder instead, so the next keystrokes cannot land in another note.
     */
    private fun moveSelectionOffRemovedNote(previousItems: List<NoteListItem>) {
        val activated = activatedNoteId ?: return

        if (pendingSelectFirstNote || pendingSelectedNoteId != null ||
            currentItems.any { it.simperiumKey == activated } || !isTrashedOrDeleted(activated)
        ) {
            return
        }

        val notesActivity = getActivity() as? NotesActivity
        if (notesActivity != null && notesActivity.isEditingInPane()) {
            activatedNoteId = null
            pendingSelectedNoteId = null
            notesActivity.leaveRemovedNoteInPane()
            return
        }

        val remainingItems = currentItems.associateBy { it.simperiumKey }
        val removedPosition = previousItems.indexOfFirst { it.simperiumKey == activated }
        val noteToSelect = if (removedPosition < 0) {
            currentItems.firstOrNull()
        } else {
            previousItems.subList(removedPosition + 1, previousItems.size)
                .firstNotNullOfOrNull { remainingItems[it.simperiumKey] }
                ?: previousItems.subList(0, removedPosition).asReversed()
                    .firstNotNullOfOrNull { remainingItems[it.simperiumKey] }
        }

        selectInPlaceOfRemovedNote(noteToSelect)
    }

    private fun isTrashedOrDeleted(key: String): Boolean = try {
        notesBucket.get(key).isDeleted
    } catch (exception: BucketObjectMissingException) {
        true
    }

    override fun onDestroyActionMode(mode: ActionMode) {
        callbacks.onActionModeDestroyed()
        actionMode = null
        selectedKeys.clear()
        val activity = getActivity()
        if (activity != null) {
            setActivateOnItemClick(DisplayUtils.isLargeScreenLandscape(activity))
            if (pendingSelectedNoteId == null && activity is NotesActivity) {
                activity.showDetailPlaceholder()
            }
        } else {
            submitAdapterRows()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(requireContext()))
        AppLog.add(Type.SCREEN, "Created (NoteListFragment)")
        mViewModel = ViewModelProvider(this)[NoteListViewModel::class.java]

        if (savedInstanceState != null) {
            mViewModel.stopSearching()
            mViewModel.clearSearchQuery()
        }
    }

    fun getPrefs() {
        isCondensedNoteList = PrefUtils.getBoolPref(getActivity(), PrefUtils.PREF_CONDENSED_LIST, false)
        titleFontSize = PrefUtils.getFontSize(getActivity())
        previewFontSize = titleFontSize - 2
        sortOrder = PrefUtils.getIntPref(getActivity(), PrefUtils.PREF_SORT_ORDER)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? = inflater.inflate(R.layout.fragment_notes_list, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity()
        // A rebuilt screen, or one opened again from Recents, keeps the intent of a shortcut that was handled.
        if (savedInstanceState == null &&
            activity is NotesActivity &&
            ACTION_NEW_NOTE == activity.intent.action &&
            activity.intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 &&
            !activity.userIsUnauthorized()
        ) {
            createNewNote("", "new_note_shortcut")
        }

        if (savedInstanceState != null) {
            activatedNoteId = savedInstanceState.getString(STATE_ACTIVATED_NOTE_ID)
        }

        getPrefs()

        rootView = view.findViewById(R.id.list_root)

        val emptyLayout = view.findViewById<LinearLayout>(android.R.id.empty)
        emptyView = emptyLayout
        emptyLayout.visibility = View.GONE
        emptyViewButton = emptyLayout.findViewById(R.id.button)
        emptyViewImage = emptyLayout.findViewById(R.id.image)
        emptyViewText = emptyLayout.findViewById(R.id.text)
        setEmptyListImage(R.drawable.ic_notes_24dp)
        setEmptyListMessage(getString(R.string.empty_notes_all))
        val divider = view.findViewById<View>(R.id.divider_line)
        dividerLine = divider

        val fab = view.findViewById<FloatingActionButton>(R.id.fab_button)
        floatingActionButton = fab
        fab.setOnClickListener { createNewNote("", "action_bar_button") }
        fab.setOnLongClickListener { v ->
            if (v.isHapticFeedbackEnabled) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }

            Toast.makeText(
                context,
                requireContext().getString(R.string.new_note),
                Toast.LENGTH_SHORT,
            ).show()
            true
        }

        suggestionLayout = view.findViewById(R.id.suggestion_layout)
        suggestionList = view.findViewById(R.id.suggestion_list)
        suggestionAdapter = SuggestionAdapter(arrayListOf())
        suggestionList.adapter = suggestionAdapter
        suggestionList.layoutManager = LinearLayoutManager(requireContext())

        val recyclerView = view.findViewById<RecyclerView>(android.R.id.list)
        list = recyclerView
        shownRequest = null
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        mNotesAdapter = NoteListAdapter(activity, this)
        recyclerView.adapter = mNotesAdapter

        if (DisplayUtils.isLargeScreenLandscape(activity)) {
            setActivateOnItemClick(true)
            divider.visibility = View.VISIBLE
        }

        mViewModel.noteList.observe(viewLifecycleOwner) { update -> onNoteListUpdated(update) }
        mViewModel.suggestions.observe(viewLifecycleOwner) { update -> onSuggestionsUpdated(update) }

        markedNoteKeys = syncStatusRepository.syncState.value.markedNoteKeys
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                syncStatusRepository.syncState.collect { state ->
                    if (markedNoteKeys != state.markedNoteKeys) {
                        markedNoteKeys = state.markedNoteKeys
                        submitAdapterRows()
                        // The flow keeps only the latest, so a backlog resubmits the list at most this often.
                        delay(SYNC_ROWS_INTERVAL_MILLIS)
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        actionMode?.finish()
        super.onDestroyView()
    }

    private fun onSuggestionsUpdated(update: SuggestionsUpdate) {
        if (update.isRecentSearches) {
            suggestionAdapter.updateItems(update.suggestions)
        } else {
            suggestionAdapter = SuggestionAdapter(update.suggestions)
            suggestionList.adapter = suggestionAdapter
        }
    }

    private fun onNoteListUpdated(update: NoteListUpdate) {
        val activity = getActivity()
        if (activity == null || activity.isFinishing) {
            return
        }

        renderedSearchSnapshot = update.searchSnapshot
        val previousItems = currentItems
        currentItems = update.items
        currentRequest = update.request
        pruneSelectionToCurrentItems()
        updateEmptyView(currentItems.isEmpty())

        if (update.consumeSideEffects()) {
            // Search results never open by themselves; the first note waits until the search closes.
            val isFirstNotePending = activity is NotesActivity && !mViewModel.isSearching &&
                activity.takePendingFirstNote(currentItems.isNotEmpty())

            if ((update.isFromNavSelect || isFirstNotePending) && DisplayUtils.isLargeScreenLandscape(activity)) {
                if (currentItems.isEmpty()) {
                    pendingSelectFirstNote = false
                    if (activity is NotesActivity) {
                        activity.showDetailPlaceholder()
                    }
                } else {
                    pendingSelectFirstNote = true
                }
            } else if (DisplayUtils.isLargeScreenLandscape(activity)) {
                moveSelectionOffRemovedNote(previousItems)
            }

            if (activity is NotesActivity) {
                activity.updateTrashMenuItem(true)
            }
        }

        submitAdapterRows()
    }

    private fun pruneSelectionToCurrentItems() {
        if (selectedKeys.isEmpty()) {
            return
        }

        val validKeys = HashSet<String>(currentItems.size)
        for (item in currentItems) {
            validKeys.add(item.simperiumKey)
        }
        selectedKeys.retainAll(validKeys)

        if (actionMode != null) {
            if (selectedKeys.isEmpty()) {
                actionMode?.finish()
            } else {
                updateActionModeTitle()
            }
        }
    }

    private fun updateEmptyView(isEmpty: Boolean) {
        emptyView?.visibility = if (isEmpty) View.VISIBLE else View.GONE
        list?.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private fun isRowActivated(simperiumKey: String): Boolean {
        if (actionMode != null) {
            return selectedKeys.contains(simperiumKey)
        }
        return activateOnItemClickEnabled && simperiumKey == activatedNoteId
    }

    private fun submitAdapterRows() {
        if (!::mNotesAdapter.isInitialized) {
            return
        }

        val config = NoteListDisplayConfig(
            ::mViewModel.isInitialized && mViewModel.isSearching,
            renderedSearchSnapshot,
            isCondensedNoteList,
            titleFontSize,
            previewFontSize,
            sortOrder,
        )

        val rows = currentItems.map { item ->
            NoteListRow(
                item = item,
                displayConfig = config,
                isActivated = isRowActivated(item.simperiumKey),
                isPendingSync = markedNoteKeys.contains(item.simperiumKey),
            )
        }

        mNotesAdapter.submitList(rows, this::onRowsCommitted)
    }

    private fun onRowsCommitted() {
        val activity = getActivity()
        if (!isAdded || activity == null || activity.isFinishing) {
            return
        }

        keepListAtTop()

        if (pendingSelectFirstNote) {
            pendingSelectFirstNote = false
            selectFirstNote()
        }

        val pendingNoteId = pendingSelectedNoteId
        if (pendingNoteId != null) {
            pendingSelectedNoteId = null
            setNoteSelected(pendingNoteId)
        }
    }

    // A RecyclerView follows its first row, so notes that arrive or move above it would be out of sight. Runs once the
    // rows are in, as a newer submit drops an older one's callback, and before they are laid out, so the list still
    // tells where it is.
    private fun keepListAtTop() {
        val recyclerView = list ?: return
        val request = currentRequest ?: return
        val shown = shownRequest
        // Behind the search suggestions the list is out of sight, so it is not one the user sees change.
        val isCovered = suggestionLayout.visibility == View.VISIBLE
        val isRenamed = request.filter == renamedTag && shown?.filter is NoteFilter.InTag &&
            shown.copy(filter = request.filter) == request
        if (request.filter == renamedTag) {
            renamedTag = null
        }
        if (!isCovered) {
            shownRequest = request
        }

        if (!isCovered && !isRenamed && shown != null && shown != request) {
            // Another list starts at its top, or at the note a link asked for.
            val linked = currentItems.indexOfFirst { it.simperiumKey == noteToShow }
            noteToShow = null
            // With an offset, as a row left part way by a scroll in the old list would otherwise stay there.
            recyclerView.stopScroll()
            (recyclerView.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(linked.coerceAtLeast(0), 0)
        } else if (recyclerView.isRestingAtTop()) {
            // Not the view's own scrollToPosition, which also flashes the scrollbar.
            recyclerView.layoutManager?.scrollToPosition(0)
        } else if (!isCovered) {
            recyclerView.holdPlaceWhenFirstRowMovesUp()
        }
    }

    // The layout follows its first row wherever that goes. When that row moved up and away, hold the first one that
    // did not, so the rows in sight keep their numbers, as in the ListView.
    private fun RecyclerView.holdPlaceWhenFirstRowMovesUp() {
        val manager = layoutManager as LinearLayoutManager
        if (manager.isSmoothScrolling) return
        val rows = (0 until manager.childCount).map { manager.getChildAt(it)!! }
            .filter { getChildAdapterPosition(it) != RecyclerView.NO_POSITION }
        // How far a row is going, with the changes not yet laid out.
        fun move(row: View) = getChildAdapterPosition(row) - getChildLayoutPosition(row)
        if (rows.isEmpty() || move(rows.first()) >= 0) return
        val anchor = rows.firstOrNull { move(it) >= 0 } ?: return

        val margin = (anchor.layoutParams as ViewGroup.MarginLayoutParams).topMargin
        val offset = manager.getDecoratedTop(anchor) - margin - paddingTop
        manager.scrollToPositionWithOffset(getChildAdapterPosition(anchor), offset)
    }

    // Not while it is being dragged or is on its way to a note, which scrolling would stop.
    private fun RecyclerView.isRestingAtTop() = childCount > 0 && !canScrollVertically(-1) &&
        scrollState == RecyclerView.SCROLL_STATE_IDLE && layoutManager?.isSmoothScrolling != true

    fun showListPadding(show: Boolean) {
        val recyclerView = list ?: return
        recyclerView.setPadding(
            recyclerView.paddingLeft,
            recyclerView.paddingTop,
            recyclerView.paddingRight,
            if (show) resources.getDimension(R.dimen.note_list_item_padding_bottom_button).toInt() else 0,
        )
    }

    fun createNewNote(title: String, label: String) {
        if (!isAdded) {
            return
        }

        addNote(title)
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.LIST_NOTE_CREATED,
            AnalyticsTracker.CATEGORY_NOTE,
            label,
        )
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)

        if (context !is Callbacks) {
            throw IllegalStateException("Activity must implement fragment's callbacks.")
        }

        callbacks = context
    }

    override fun onResume() {
        super.onResume()
        getPrefs()

        if (mViewModel.isSearching) {
            mViewModel.refreshListForSearch()
        } else {
            refreshList()
        }
    }

    override fun onPause() {
        super.onPause()
        AppLog.add(Type.SCREEN, "Paused (NoteListFragment)")
    }

    override fun onDetach() {
        super.onDetach()
        callbacks = defaultCallbacks
    }

    fun setEmptyListButton(message: String) {
        val button = emptyViewButton ?: return
        if (message.isNotEmpty()) {
            button.visibility = View.VISIBLE
            button.text = message
        } else {
            button.visibility = View.GONE
        }
    }

    fun setEmptyListImage(@DrawableRes image: Int) {
        val imageView = emptyViewImage ?: return
        if (image != -1) {
            imageView.visibility = View.VISIBLE
            imageView.setImageResource(image)
        } else {
            imageView.visibility = View.GONE
        }
    }

    fun setEmptyListMessage(message: String) {
        emptyViewText?.text = message
    }

    fun selectFirstNote() {
        if (currentItems.isNotEmpty()) {
            val selectedNote = currentItems[0]
            callbacks.onNoteSelected(
                selectedNote.simperiumKey,
                null,
                selectedNote.isMarkdownEnabled,
                selectedNote.isPreviewEnabled,
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val activated = activatedNoteId
        if (activated != null) {
            outState.putString(STATE_ACTIVATED_NOTE_ID, activated)
        }
    }

    fun setLongClickable(longClickable: Boolean) {
        this.longClickable = longClickable
        if (!longClickable) {
            actionMode?.finish()
        }
    }

    fun isLongClickable(): Boolean = longClickable

    fun setActivateOnItemClick(activateOnItemClick: Boolean) {
        activateOnItemClickEnabled = activateOnItemClick
        if (!activateOnItemClick) {
            activatedNoteId = null
        }
        submitAdapterRows()
    }

    fun setActivatedPosition(position: Int) {
        activatedNoteId = if (position < 0 || position >= currentItems.size) {
            null
        } else {
            currentItems[position].simperiumKey
        }
        submitAdapterRows()
    }

    fun clearActivatedNote() {
        activatedNoteId = null
        pendingSelectedNoteId = null
        submitAdapterRows()
    }

    // The list of a renamed tag is the one already shown, not one the user picked.
    fun onSelectedTagRenamed(filter: NoteFilter) {
        renamedTag = filter
    }

    fun scrollToNote(noteId: String?) {
        if (noteId == null) {
            return
        }
        val recyclerView = list ?: return

        // Set as soon as the list is asked for, before its rows come. A search reads all notes whatever is selected.
        val shown = shownRequest
        if (!mViewModel.isSearching && shown != null && shown.filter != mViewModel.filter) {
            noteToShow = noteId
        }

        for (i in currentItems.indices) {
            if (noteId == currentItems[i].simperiumKey) {
                recyclerView.smoothScrollToPosition(i)
                break
            }
        }
    }

    fun setDividerVisible(visible: Boolean) {
        dividerLine?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun setFloatingActionButtonVisible(visible: Boolean) {
        val fab = floatingActionButton ?: return

        if (visible) {
            fab.show()
        } else {
            fab.hide()
        }
    }

    @JvmOverloads
    fun refreshList(fromNav: Boolean = false) {
        // Detached-refresh contract, pinned by NoteListFragmentLifecycleTest: schedule nothing,
        // throw nothing. The guard must run before any view model access because a never-attached
        // fragment has no view model at all.
        val fragmentContext = context ?: return

        val activity = getActivity()
        if (activity !is NotesActivity) {
            return
        }

        mViewModel.refreshList(activity.selectedTag.getFilter(), fromNav)

        if (!fromNav) {
            WidgetUtils.updateNoteWidgets(fragmentContext.applicationContext)
        }
    }

    fun refreshListFromNavSelect() {
        refreshList(true)
    }

    fun addNote(title: String) {
        val notesActivity = requireActivity() as NotesActivity

        if (!DisplayUtils.isLargeScreenLandscape(notesActivity)) {
            notesActivity.muteNoteChanges()
        }

        val note = notesBucket.newObject()
        note.content = title
        note.creationDate = Calendar.getInstance()
        note.modificationDate = note.creationDate
        note.isMarkdownEnabled = PrefUtils.getBoolPref(getActivity(), PrefUtils.PREF_MARKDOWN_ENABLED, false)

        // Tag the note only when a custom tag is selected. Go by the filter, not the display name, so a
        // custom tag named like "Trash" or "All Notes" is still applied.
        val selectedTagFilter = notesActivity.selectedTag.getFilter()
        if (selectedTagFilter is NoteFilter.InTag) {
            note.setTagString(selectedTagFilter.tagName)
        }

        note.save()

        if (DisplayUtils.isLargeScreenLandscape(notesActivity)) {
            Handler(Looper.getMainLooper()).postDelayed({
                callbacks.onNoteSelected(
                    note.simperiumKey,
                    null,
                    note.isMarkdownEnabled,
                    note.isPreviewEnabled,
                )
            }, 50)
        } else {
            val arguments = Bundle()
            arguments.putString(NoteEditorFragment.ARG_ITEM_ID, note.simperiumKey)
            arguments.putBoolean(NoteEditorFragment.ARG_NEW_NOTE, true)
            arguments.putBoolean(NoteEditorFragment.ARG_MARKDOWN_ENABLED, note.isMarkdownEnabled)
            arguments.putBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED, note.isPreviewEnabled)
            val editNoteIntent = Intent(notesActivity, NoteEditorActivity::class.java)
            editNoteIntent.putExtras(arguments)

            notesActivity.launchNoteEditor(editNoteIntent)
        }
    }

    fun setNoteSelected(selectedNoteId: String?) {
        if (selectedNoteId != null) {
            for (i in currentItems.indices) {
                if (selectedNoteId == currentItems[i].simperiumKey) {
                    activatedNoteId = selectedNoteId
                    pendingSelectedNoteId = null
                    submitAdapterRows()
                    return
                }
            }

            // Didn't find the note yet; try again once the next list update commits.
            pendingSelectedNoteId = selectedNoteId
        }
    }

    fun searchNotes(searchString: String, isSubmit: Boolean) {
        suggestionLayout.visibility = if (isSubmit) View.GONE else View.VISIBLE
        mViewModel.searchNotes(searchString, isSubmit)
    }

    fun clearSearch() {
        mViewModel.stopSearching()
        suggestionLayout.visibility = View.GONE
        if (mViewModel.hasSearchQuery()) {
            mViewModel.clearSearchQuery()
        }
        refreshList()
    }

    fun addSearchItem(item: String, index: Int) {
        mViewModel.addRecentSearch(item, index)
    }

    interface Callbacks {
        fun onActionModeCreated()

        fun onActionModeDestroyed()

        fun onNoteSelected(
            noteID: String,
            matchOffsets: String?,
            isMarkdownEnabled: Boolean,
            isPreviewEnabled: Boolean,
        )
    }

    private inner class SuggestionAdapter(suggestions: List<Suggestion>) :
        RecyclerView.Adapter<SuggestionAdapter.ViewHolder>() {
        private val items = ArrayList(suggestions)

        override fun getItemCount(): Int = items.size

        override fun getItemViewType(position: Int): Int = items[position].type

        @SuppressLint("SetTextI18n")
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            when (holder.viewType) {
                Suggestion.Type.HISTORY -> {
                    holder.suggestionText.text = items[position].name
                    holder.suggestionIcon.setImageResource(R.drawable.ic_history_24dp)
                    holder.buttonDelete.visibility = View.VISIBLE
                }

                Suggestion.Type.QUERY -> {
                    holder.suggestionText.text = items[position].name
                    holder.suggestionIcon.setImageResource(R.drawable.ic_search_24dp)
                    holder.buttonDelete.visibility = View.GONE
                }

                Suggestion.Type.TAG -> {
                    holder.suggestionText.text = SearchQueryBuilder.TAG_PREFIX + items[position].name
                    holder.suggestionIcon.setImageResource(R.drawable.ic_tag_24dp)
                    holder.buttonDelete.visibility = View.GONE
                }
            }

            holder.buttonDelete.setOnClickListener {
                if (!isAdded) {
                    return@setOnClickListener
                }

                val item = holder.suggestionText.text.toString()
                mViewModel.removeRecentSearch(item)
                Snackbar
                    .make(requireView(), R.string.snackbar_deleted_recent_search, Snackbar.LENGTH_LONG)
                    .setAction(getString(R.string.undo)) { mViewModel.restoreRemovedRecentSearch(item) }
                    .show()
            }
            holder.buttonDelete.setOnLongClickListener { v ->
                if (v.isHapticFeedbackEnabled) {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }

                Toast.makeText(
                    context,
                    requireContext().getString(R.string.description_delete_item),
                    Toast.LENGTH_SHORT,
                ).show()
                true
            }

            holder.itemView.setOnClickListener {
                val activity = getActivity()
                if (activity is NotesActivity) {
                    activity.submitSearch(holder.suggestionText.text.toString())
                }

                if (holder.viewType == Suggestion.Type.HISTORY) {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.RECENT_SEARCH_TAPPED,
                        AnalyticsTracker.CATEGORY_SEARCH,
                        "recent_search_tapped",
                    )
                }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val itemView = LayoutInflater.from(requireContext())
                .inflate(R.layout.search_suggestion, parent, false)
            return ViewHolder(itemView, viewType)
        }

        private inner class ViewHolder(itemView: View, val viewType: Int) : RecyclerView.ViewHolder(itemView) {
            val buttonDelete: ImageButton = itemView.findViewById(R.id.suggestion_delete)
            val suggestionIcon: ImageView = itemView.findViewById(R.id.suggestion_icon)
            val suggestionText: TextView = itemView.findViewById(R.id.suggestion_text)
        }

        internal fun updateItems(suggestions: List<Suggestion>) {
            val diffResult = DiffUtil.calculateDiff(SuggestionDiffCallback(items, suggestions))
            items.clear()
            items.addAll(suggestions)
            diffResult.dispatchUpdatesTo(this)
        }
    }

    private class SuggestionDiffCallback(
        private val oldList: List<Suggestion>,
        private val newList: List<Suggestion>,
    ) : DiffUtil.Callback() {
        override fun areContentsTheSame(itemPositionOld: Int, itemPositionNew: Int): Boolean {
            val oldName = oldList[itemPositionOld].name
            return oldName?.equals(newList[itemPositionNew].name, ignoreCase = true) == true
        }

        override fun areItemsTheSame(itemPositionOld: Int, itemPositionNew: Int): Boolean {
            val oldName = oldList[itemPositionOld].name
            return oldName?.equals(newList[itemPositionNew].name, ignoreCase = true) == true
        }

        override fun getNewListSize(): Int = newList.size

        override fun getOldListSize(): Int = oldList.size
    }

    private fun showPopupMenuAtPosition(view: View, noteItem: NoteListItem) {
        val context = view.context
        if (context == null) {
            return
        }

        val popup = PopupMenu(context, view, Gravity.END)
        popup.menuInflater.inflate(R.menu.bulk_edit, popup.menu)

        if (noteItem.isDeleted || !longClickable) {
            popup.menu.removeItem(R.id.menu_pin)
            popup.menu.removeItem(R.id.menu_link)
            popup.menu.findItem(R.id.menu_trash)?.setTitle(R.string.restore)
            popup.menu.findItem(R.id.menu_delete)?.isVisible = true
        } else {
            popup.menu.findItem(R.id.menu_delete)?.isVisible = false
            popup.menu.findItem(R.id.menu_pin)?.setTitle(
                if (noteItem.isPinned) R.string.unpin_from_top else R.string.pin_to_top,
            )
        }

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.menu_link -> {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.INTERNOTE_LINK_COPIED,
                        AnalyticsTracker.CATEGORY_LINK,
                        "internote_link_copied_list",
                    )
                    copyInternalLinkWithFeedback(
                        context,
                        SimplenoteLinkify.getNoteLinkWithTitle(noteItem.title, noteItem.simperiumKey),
                    )
                    true
                }

                R.id.menu_pin -> {
                    val notesToPin = if (noteItem.isPinned) emptyList() else listOf(noteItem.simperiumKey)
                    val notesToUnpin = if (noteItem.isPinned) listOf(noteItem.simperiumKey) else emptyList()
                    mViewModel.pinNotes(notesToPin, notesToUnpin) { refreshList() }
                    true
                }

                R.id.menu_trash -> {
                    val activity = getActivity()
                    if (activity is NotesActivity) {
                        activity.trashNote(noteItem.simperiumKey, !noteItem.isDeleted)
                    }
                    true
                }

                R.id.menu_delete -> {
                    showDialogDeleteSelectedPermanently(listOf(noteItem.simperiumKey))
                    true
                }

                else -> false
            }
        }

        popup.show()
    }

    companion object {
        private const val SYNC_ROWS_INTERVAL_MILLIS = 500L
        private const val STATE_ACTIVATED_NOTE_ID = "activated_note_id"
        const val ACTION_NEW_NOTE = "com.automattic.simplenote.NEW_NOTE"

        private val defaultCallbacks = object : Callbacks {
            override fun onActionModeCreated() {}

            override fun onActionModeDestroyed() {}

            override fun onNoteSelected(
                noteID: String,
                matchOffsets: String?,
                isMarkdownEnabled: Boolean,
                isPreviewEnabled: Boolean,
            ) {
            }
        }
    }
}
