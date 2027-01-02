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
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.models.Suggestion
import com.automattic.simplenote.models.nullIfTooLong
import com.automattic.simplenote.repositories.SyncStatusRepository
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.AccessibilityUtils
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.DrawableUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.utils.WidgetUtils
import com.automattic.simplenote.viewmodels.NoteListUpdate
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.automattic.simplenote.viewmodels.SuggestionsUpdate
import com.automattic.simplenote.widgets.RobotoRegularTextView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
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
    private var isDetachingActionModeForDestroyView = false
    var rootView: View? = null
        private set
    private var emptyView: LinearLayout? = null
    private var loadingView: View? = null
    private val showLoading = Runnable {
        loadingView?.visibility = View.VISIBLE
        // A hidden list would hand its focus to the note beside it, which would then take the typing without a
        // keyboard, and lose it to the list once the rows come. The loading text holds it meanwhile.
        if (list?.hasFocus() == true) {
            loadingView?.isFocusableInTouchMode = true
            loadingView?.requestFocus()
        }
        list?.visibility = View.INVISIBLE
    }
    private var emptyViewButton: RobotoRegularTextView? = null
    private var emptyViewImage: ImageView? = null
    private var emptyViewText: TextView? = null
    private var dividerLine: View? = null
    private var floatingActionButton: FloatingActionButton? = null
    private var isCondensedNoteList = false
    private var activateOnItemClickEnabled = false
    private var pendingSelectFirstNote = false
    private var list: RecyclerView? = null
    private lateinit var searchChipStrip: View
    private lateinit var searchChipGroup: ChipGroup
    private var activatedNoteId: String? = null
    private var pendingSelectedNoteId: String? = null
    private lateinit var mViewModel: NoteListViewModel
    private var currentSuggestions: List<Suggestion> = emptyList()

    /** What the chips on screen were built from. */
    private var renderedChips: Triple<NoteFilter?, NoteFilter, List<Pair<Int, String>>>? = null

    val isSearching: Boolean
        get() = ::mViewModel.isInitialized && mViewModel.isSearching

    val searchQuery: String
        get() = mViewModel.searchString.orEmpty()

    val searchScope: NoteFilter
        get() = mViewModel.activeSearchFilter
    private var currentItems: List<NoteListItem> = emptyList()

    // The last list that had all of its notes, which shows where one that left it was.
    private var completeItems: List<NoteListItem> = emptyList()
    private var currentRequest: NoteSearchRequest? = null
    private var shownRequest: NoteSearchRequest? = null

    // The note a link asked for while the list to show it in was still being read.
    private var noteToShow: String? = null

    // The selected tag under its new name, until its list comes.
    private var renamedTag: NoteFilter? = null
    private var renamedFrom: NoteFilter? = null
    private var markedNoteKeys: Set<String> = emptySet()

    // The ViewModel's own set, so it changes with every change made there.
    private var selectedKeys: Set<String> = emptySet()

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

        if (mViewModel.isSearching) {
            val activeQuery = mViewModel.searchString
            if (!activeQuery.isNullOrBlank()) {
                mViewModel.addRecentSearch(activeQuery, 0)
            }
        }

        (activity as? NotesActivity)?.replaceLinkedNoteRead(null)
        callbacks.onNoteSelected(
            item.simperiumKey,
            item.matchOffsets,
            item.isMarkdownEnabled,
            item.isPreviewEnabled,
        )
    }

    override fun onNoteLongClick(item: NoteListItem, position: Int): Boolean {
        if (!isAdded) {
            return false
        }

        if (actionMode == null) {
            mViewModel.startSelection(item.simperiumKey)
            actionMode = requireActivity().startActionMode(this)
            if (actionMode == null) {
                mViewModel.clearSelection()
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
        mViewModel.toggleSelection(simperiumKey)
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
        val allPinned = isWholeSelectionPinned()
        menu.findItem(R.id.menu_link)?.isVisible = !holdsTrashed
        menu.findItem(R.id.menu_pin)?.apply {
            isVisible = !holdsTrashed
            setTitle(if (allPinned) R.string.unpin_from_top else R.string.pin_to_top)
            setIcon(if (allPinned) R.drawable.ic_unpin_24dp else R.drawable.ic_pinned_24dp)
        }
        menu.findItem(R.id.menu_trash)?.apply {
            isVisible = true
            setTitle(if (restores) R.string.restore else R.string.trash)
            setIcon(if (restores) R.drawable.ic_restore_24dp else R.drawable.ic_trash_24dp)
        }
        menu.findItem(R.id.menu_delete)?.isVisible = isWholeSelectionTrashed()
        DrawableUtils.tintMenuWithAttribute(requireActivity(), menu, R.attr.colorPrimary)
    }

    private fun isWholeSelectionPinned(): Boolean {
        val selected = currentItems.filter { it.simperiumKey in selectedKeys }
        return selected.isNotEmpty() && selected.all { it.isPinned }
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
        val allPinned = isWholeSelectionPinned()
        val notesToPin = mutableListOf<String>()
        val notesToUnpin = mutableListOf<String>()

        for (note in currentItems) {
            if (selectedKeys.contains(note.simperiumKey)) {
                if (allPinned) {
                    notesToUnpin.add(note.simperiumKey)
                } else if (!note.isPinned) {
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
            } else if (notesToRestore.isNotEmpty()) {
                callbacks.onNotesRestored(notesToRestore)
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
        MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_Simplestyle_Dialog_Destructive)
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
        actionMode?.finish()
        mViewModel.permanentlyDeleteNotes(noteIds) { kept ->
            if (!isDetached && isAdded) {
                // The pane emptied before the delete; leave a note the user opened meanwhile.
                if (removesOpenNote && !hasSelection()) {
                    val keptOpenNote = kept.firstOrNull { it.simperiumKey == openNote }
                    if (keptOpenNote == null) finishLocalRemoval(noteToOpen) else openKeptNote(keptOpenNote)
                }
                refreshList()
            }
        }
    }

    // Into the two-pane editor again, which ending the selection emptied.
    private fun openKeptNote(note: Note) {
        val activity = getActivity()
        if (activity != null && DisplayUtils.isTwoPane(activity)) {
            callbacks.onNoteSelected(note.simperiumKey, null, note.isMarkdownEnabled, note.isPreviewEnabled)
            keepSelection(note.simperiumKey)
        }
    }

    // After [beginLocalRemoval], for a note that stays after all: it is the pane's note again, listed or not.
    fun keepSelection(key: String) {
        activatedNoteId = key
        pendingSelectedNoteId = null
        pendingSelectFirstNote = false
        submitAdapterRows()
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

    private fun positionsForKeys(keys: Collection<String>, items: List<NoteListItem> = currentItems): List<Int> =
        items.indices.filter { items[it].simperiumKey in keys }

    // The first rows of a search may not reach the note, so the last complete list shows what is next to it.
    private fun itemsHolding(key: String?) =
        currentItems.takeIf { items -> items.any { it.simperiumKey == key } } ?: completeItems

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
        if (activity == null || !DisplayUtils.isTwoPane(activity)) {
            return
        }

        val activated = activatedNoteId
        // What was trashed from the rows on screen is looked for there, whichever note is open.
        val items = currentItems.takeIf { rows -> rows.any { it.simperiumKey in trashedNoteIds } }
            ?: itemsHolding(activated)
        var deletedNotesPositions = positionsForKeys(trashedNoteIds, items)
        if (deletedNotesPositions.isEmpty() && activated != null) {
            deletedNotesPositions = positionsForKeys(listOf(activated), items)
        }
        if (deletedNotesPositions.isEmpty()) {
            return
        }

        val firstDeletedNote = deletedNotesPositions[0]
        var positionToSelect = -1
        for (i in (firstDeletedNote + 1) until items.size) {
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

        selectInPlaceOfRemovedNote(if (positionToSelect != -1) items[positionToSelect] else null)
    }

    /**
     * The user removes notes for good from here: Delete forever removes [removedKeys], Empty Trash every trashed
     * note. Simperium removes them one at a time, and the list refreshes in between. Clear the selection first,
     * so none of those refreshes takes the move for a note deleted elsewhere. Returns the note to open once the
     * removal is done: the next note after the open one that the list keeps, else the one before it, or null.
     */
    fun beginLocalRemoval(removedKeys: Collection<String>?): String? {
        val activated = activatedNoteId
        val items = itemsHolding(activated)
        val removedPosition = items.indexOfFirst { it.simperiumKey == activated }
        val noteToOpen = if (removedKeys == null || removedPosition < 0) {
            null
        } else {
            val keeps = { item: NoteListItem -> item.simperiumKey !in removedKeys }
            items.subList(removedPosition + 1, items.size).firstOrNull(keeps)
                ?: items.subList(0, removedPosition).lastOrNull(keeps)
        }

        activatedNoteId = null
        pendingSelectedNoteId = null
        pendingSelectFirstNote = false
        submitAdapterRows()
        return noteToOpen?.simperiumKey
    }

    // Something was opened or typed in the pane, so a list on its way no longer opens its first note over it.
    fun endPick() {
        pendingSelectFirstNote = false
        if (::mViewModel.isInitialized) {
            mViewModel.endPick()
        }
    }

    // True while the list has a note selected for the pane, or is about to select one.
    fun hasSelection(): Boolean = activatedNoteId != null || pendingSelectedNoteId != null || pendingSelectFirstNote

    // After [beginLocalRemoval]: opens the note it returned if the list still has it, else the placeholder.
    fun finishLocalRemoval(noteToOpen: String?) {
        val activity = getActivity()
        if (activity == null || !DisplayUtils.isTwoPane(activity)) {
            return
        }

        selectInPlaceOfRemovedNote(itemsHolding(noteToOpen).firstOrNull { it.simperiumKey == noteToOpen })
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
        nullIfTooLong { notesBucket.get(key).isDeleted } == true
    } catch (exception: BucketObjectMissingException) {
        true
    }

    override fun onDestroyActionMode(mode: ActionMode) {
        callbacks.onActionModeDestroyed()
        actionMode = null
        val activity = getActivity()
        if (isDetachingActionModeForDestroyView || activity?.isChangingConfigurations == true) {
            return
        }
        mViewModel.clearSelection()
        if (activity != null) {
            setActivateOnItemClick(DisplayUtils.isTwoPane(activity))
            if (activity is NotesActivity && !hasValidOpenNote(activity)) {
                activity.showDetailPlaceholder()
            }
        } else {
            submitAdapterRows()
        }
    }

    private fun hasValidOpenNote(activity: NotesActivity): Boolean {
        if (pendingSelectedNoteId != null) {
            return true
        }
        val activated = activatedNoteId ?: return false
        return activity.currentNoteKey() == activated || currentItems.any { it.simperiumKey == activated }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(requireContext()))
        AppLog.add(Type.SCREEN, "Created (NoteListFragment)")
        mViewModel = ViewModelProvider(this)[NoteListViewModel::class.java]
        selectedKeys = mViewModel.currentSelectedKeys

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
        emptyViewButton = emptyLayout.findViewById<RobotoRegularTextView>(R.id.button).also { button ->
            AccessibilityUtils.setButtonRole(button)
        }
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

        searchChipStrip = view.findViewById(R.id.search_chip_strip)
        searchChipGroup = view.findViewById(R.id.search_chip_group)
        renderedChips = null

        val recyclerView = view.findViewById<RecyclerView>(android.R.id.list)
        list = recyclerView
        shownRequest = null
        // For predictive animations RecyclerView reorders all moves and changes on the main thread, which for a long
        // list in a new sort order takes minutes. The animator stays: without it a removed row drops keyboard focus.
        recyclerView.layoutManager = object : LinearLayoutManager(requireContext()) {
            override fun supportsPredictiveItemAnimations() = false
        }
        mNotesAdapter = NoteListAdapter(activity, this)
        // After a restore the adapter waits for the rows, as a layout without them drops the saved place.
        if (savedInstanceState == null) {
            recyclerView.adapter = mNotesAdapter
        }

        if (DisplayUtils.isTwoPane(activity)) {
            setActivateOnItemClick(true)
            divider.visibility = View.VISIBLE
        }

        loadingView = view.findViewById(R.id.list_loading)
        mViewModel.noteList.observe(viewLifecycleOwner) { update -> onNoteListUpdated(update) }
        // A blank list would look like one with no notes. One that is read at once shows no spinner.
        if (mViewModel.noteList.value == null) {
            loadingView?.postDelayed(showLoading, LOADING_DELAY_MILLIS)
        }
        mViewModel.suggestions.observe(viewLifecycleOwner) { update -> onSuggestionsUpdated(update) }
        mViewModel.searchScope.observe(viewLifecycleOwner) { scope ->
            renderSearchChips()
            if (mViewModel.isSearching) {
                (getActivity() as? NotesActivity)?.updateSearchHint(scope)
            }
        }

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
        val activeMode = actionMode
        if (activeMode != null) {
            isDetachingActionModeForDestroyView = true
            try {
                activeMode.finish()
            } finally {
                isDetachingActionModeForDestroyView = false
                actionMode = null
            }
        }
        loadingView?.removeCallbacks(showLoading)
        loadingView = null
        super.onDestroyView()
    }

    private fun onSuggestionsUpdated(update: SuggestionsUpdate) {
        currentSuggestions = update.suggestions
        renderSearchChips()
    }

    private fun renderSearchChips() {
        if (!::searchChipGroup.isInitialized || !::searchChipStrip.isInitialized || !isAdded) {
            return
        }

        if (!mViewModel.isSearching) {
            renderedChips = null
            searchChipGroup.removeAllViews()
            searchChipStrip.visibility = View.GONE
            return
        }

        val activeScope = mViewModel.activeSearchFilter
        val activeTagName = (activeScope as? NoteFilter.InTag)?.tagName
        var tagChips = 0
        val suggestions = currentSuggestions.mapNotNull { suggestion ->
            val name = suggestion.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val isShown = suggestion.type != Suggestion.Type.TAG ||
                (!name.equals(activeTagName, ignoreCase = true) && tagChips++ < MAX_TAG_CHIPS)
            if (isShown) suggestion.type to name else null
        }

        // Where the search was opened from.
        val place = activeScope.takeIf { it != NoteFilter.AllNotes }
            ?: (getActivity() as? NotesActivity)?.selectedTag?.getFilter()?.takeIf { it != NoteFilter.AllNotes }
        // This runs for every keystroke, which mostly leaves the chips as they are.
        val chips = Triple(place, activeScope, suggestions)
        if (renderedChips == chips) {
            return
        }
        renderedChips = chips

        val inflater = LayoutInflater.from(requireContext())
        val scroll = searchChipStrip.findViewById<HorizontalScrollView>(R.id.search_chip_scroll)
        // Whether the user can have scrolled the chips anywhere.
        val couldScroll = searchChipStrip.visibility == View.VISIBLE && searchChipGroup.width > scroll.width
        // Only the place chip is checkable.
        val oldPlace = (searchChipGroup.getChildAt(0) as? Chip)?.takeIf { it.isCheckable }
        val hadFocus = oldPlace?.isFocused == true
        // The suggestions of a new scope can replace a chip again before its first frame.
        val hadAccessibilityFocus = oldPlace != null &&
            (oldPlace.tag == AWAITING_ACCESSIBILITY_FOCUS || oldPlace.hasAccessibilityFocus())

        val newPlace = place?.let { placeChip(inflater, it, activeScope != NoteFilter.AllNotes) }
        if (newPlace == null) {
            searchChipGroup.removeAllViews()
        } else {
            // Takes the focus while the old chip is still there, so the window does not move it elsewhere.
            searchChipGroup.addView(newPlace, 0)
            if (hadFocus) newPlace.requestFocus()
            searchChipGroup.removeViews(1, searchChipGroup.childCount - 1)
            // A screen reader needs the new chip's bounds, which it has only after layout.
            if (hadAccessibilityFocus) {
                newPlace.tag = AWAITING_ACCESSIBILITY_FOCUS
                newPlace.doOnPreDraw {
                    it.tag = null
                    it.takeAccessibilityFocus()
                }
            }
        }

        for ((type, rawName) in suggestions) {
            val chip = inflater.inflate(R.layout.search_filter_chip, searchChipGroup, false) as Chip
            when (type) {
                Suggestion.Type.HISTORY -> {
                    chip.text = rawName
                    chip.chipIcon = ContextCompat.getDrawable(requireContext(), R.drawable.ic_history_24dp)
                    chip.isChipIconVisible = true
                    chip.isCloseIconVisible = true
                    // The square that removes it stays clear of the label, and of the middle of a short chip.
                    val square = resources.getDimensionPixelSize(R.dimen.minimum_target)
                    chip.textEndPadding = square - chip.closeIconStartPadding - chip.closeIconSize -
                        chip.closeIconEndPadding - chip.chipEndPadding
                    // Set after the padding, which would put back the smallest width of a touch target.
                    chip.minWidth = resources.getDimensionPixelSize(R.dimen.recent_search_chip_min_width)
                    chip.closeIconContentDescription = getString(R.string.description_delete_item)
                    chip.setOnCloseIconClickListener {
                        if (!isAdded) {
                            return@setOnCloseIconClickListener
                        }
                        mViewModel.removeRecentSearch(rawName)
                        Snackbar
                            .make(requireView(), R.string.snackbar_deleted_recent_search, Snackbar.LENGTH_LONG)
                            .setAction(getString(R.string.undo)) { mViewModel.restoreRemovedRecentSearch(rawName) }
                            .show()
                    }
                    chip.setOnClickListener {
                        (getActivity() as? NotesActivity)?.submitSearch(rawName)
                        AnalyticsTracker.track(
                            AnalyticsTracker.Stat.RECENT_SEARCH_TAPPED,
                            AnalyticsTracker.CATEGORY_SEARCH,
                            "recent_search_tapped",
                        )
                    }
                    searchChipGroup.addView(chip)
                }

                Suggestion.Type.TAG -> {
                    val tagToken = SearchQueryBuilder.TAG_PREFIX + rawName
                    chip.text = tagToken
                    chip.isChipIconVisible = false
                    chip.isCloseIconVisible = false
                    chip.setOnClickListener {
                        (getActivity() as? NotesActivity)?.applySearchChip(tagToken)
                    }
                    searchChipGroup.addView(chip)
                }

                Suggestion.Type.QUERY -> Unit
            }
        }

        searchChipStrip.visibility = if (searchChipGroup.childCount > 0) View.VISIBLE else View.GONE

        // Right to left, the first chip is at the far right, and the scroll view only starts there on its first layout.
        if (!couldScroll && searchChipGroup.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            scroll.doOnPreDraw { scroll.scrollTo(searchChipGroup.width, 0) }
        }
    }

    /** On the chip or on its remove icon, which TalkBack focuses by itself. */
    private fun Chip.hasAccessibilityFocus() = isAccessibilityFocused ||
        accessibilityNodeProvider?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) != null

    // Gives back the focus that went away with the chip this one replaces.
    @SuppressLint("AccessibilityFocus")
    private fun View.takeAccessibilityFocus() {
        performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    /** Narrows the search to the place it was opened from, or widens it again. */
    private fun placeChip(inflater: LayoutInflater, place: NoteFilter, isSelected: Boolean): Chip {
        val label = when (place) {
            is NoteFilter.InTag -> place.tagName
            NoteFilter.Untagged -> getString(R.string.untagged_notes)
            NoteFilter.Trash -> getString(R.string.trash)
            NoteFilter.AllNotes -> ""
        }
        val layout = if (isSelected) R.layout.search_scope_chip else R.layout.search_filter_chip
        val chip = inflater.inflate(layout, searchChipGroup, false) as Chip
        chip.text = getString(R.string.search_scope_chip, label)
        // Checkable, so that TalkBack says whether it is selected.
        chip.isCheckable = true
        chip.isCheckedIconVisible = false
        chip.isChecked = isSelected
        val toggle = View.OnClickListener {
            if (isSelected) mViewModel.clearSearchScope() else mViewModel.setSearchScope(place)
            hideEmptyViewOfAnotherList(mViewModel.activeSearchFilter, mViewModel.searchString)
        }
        chip.setOnClickListener(toggle)
        if (isSelected) {
            chip.closeIconContentDescription = getString(R.string.search_scope_chip_remove_content_description, label)
            chip.setOnCloseIconClickListener(toggle)
        } else {
            chip.isCloseIconVisible = false
        }
        return chip
    }

    private fun onNoteListUpdated(update: NoteListUpdate) {
        val activity = getActivity()
        if (activity == null || activity.isFinishing) {
            return
        }

        // The first rows of a search are only something to look at while the rest is read. Selected notes, and a
        // place held through a rename, wait for all of it.
        if (update.isPartial && (selectedKeys.isNotEmpty() || update.request?.filter == renamedTag)) {
            return
        }

        renderedSearchSnapshot = update.searchSnapshot
        // A note opened from the first rows of a search may be new since the last complete list.
        val previousItems = completeItems.takeIf { items -> items.any { it.simperiumKey == activatedNoteId } }
            ?: currentItems
        currentItems = update.items
        currentRequest = update.request
        if (!update.isPartial) {
            completeItems = update.items
            pruneSelectionToCurrentItems()
        }
        // Rows that gave way, to the loading text or the empty view, would come back and fade out with another list.
        val hasGivenWay = list?.visibility != View.VISIBLE
        showListAgain()

        if (update.consumeSideEffects()) {
            // Search results never open by themselves; the first note waits until the search closes.
            val isFirstNotePending = activity is NotesActivity && !mViewModel.isSearching &&
                activity.takePendingFirstNote(currentItems.isNotEmpty())
            val isPick = update.isFromNavSelect && mViewModel.takePick()
            val isPickEnded = update.isFromNavSelect && !isPick

            if ((isPick || isFirstNotePending) && DisplayUtils.isTwoPane(activity)) {
                if (currentItems.isEmpty()) {
                    pendingSelectFirstNote = false
                    if (activity is NotesActivity) {
                        activity.showDetailPlaceholder()
                    }
                } else {
                    pendingSelectFirstNote = true
                }
            } else if (!update.isPartial && !isPickEnded && DisplayUtils.isTwoPane(activity)) {
                moveSelectionOffRemovedNote(previousItems)
            }

            if (activity is NotesActivity) {
                activity.updateTrashMenuItem(true)
            }
        }

        // Another list starts at its top, so no row has a place to keep in it. Comparing two long lists takes long, and
        // longest when every row moved, as with a new sort order.
        val isShownAnew = update.isPartial || update.request?.let(::isAnotherList) == true
        // Notes on their way in would be faded in, so the first frame of a list view would be without them.
        val isFirstRows = shownRequest == null && currentItems.isNotEmpty()
        if (isFirstRows ||
            isShownAnew && (hasGivenWay || maxOf(mNotesAdapter.itemCount, currentItems.size) > LONG_LIST_ROWS)
        ) {
            swapOutRows()
        }
        // All of them: a place further down than the first rows of a list would be lost too.
        if (list?.adapter == null && currentItems.isNotEmpty() && !update.isPartial) {
            // First rows it still holds would be what is laid out, until the comparison with all of them ends.
            mNotesAdapter.submitList(null)
            list?.adapter = mNotesAdapter
        }
        submitAdapterRows()
        returnFocus()
    }

    // The next rows then go in without a comparison, within the same frame. The item animator would fade the old ones
    // out first, or the new ones in, and leave the list blank, so it sits this layout out.
    private fun swapOutRows() {
        list?.let { recyclerView ->
            val animator = recyclerView.itemAnimator ?: return@let
            recyclerView.itemAnimator = null
            recyclerView.doOnPreDraw { recyclerView.itemAnimator = animator }
        }
        mNotesAdapter.submitList(null)
    }

    private fun pruneSelectionToCurrentItems() {
        if (selectedKeys.isEmpty()) {
            return
        }

        val validKeys = HashSet<String>(currentItems.size)
        for (item in currentItems) {
            validKeys.add(item.simperiumKey)
        }
        mViewModel.pruneSelection(validKeys)

        if (actionMode != null) {
            if (selectedKeys.isEmpty()) {
                actionMode?.finish()
            } else {
                updateActionModeTitle()
            }
        } else if (selectedKeys.isNotEmpty() && isAdded) {
            actionMode = requireActivity().startActionMode(this)
            if (actionMode == null) {
                mViewModel.clearSelection()
            } else {
                updateActionModeTitle()
            }
        }
    }

    private fun showListAgain() {
        loadingView?.removeCallbacks(showLoading)
        // With the focus it stays until returnFocus(), as hiding it would hand the focus to the note.
        if (loadingView?.isFocused != true) {
            loadingView?.visibility = View.GONE
        }
        updateEmptyView(currentItems.isEmpty())
    }

    // Only once the rows are the ones to stay, as a focused row that is swapped out takes the focus with it.
    private fun returnFocus() {
        // Unless the focus was moved meanwhile.
        if (loadingView?.isFocused == true) {
            list?.requestFocus()
        }
        loadingView?.visibility = View.GONE
        loadingView?.isFocusable = false
    }

    private fun updateEmptyView(isEmpty: Boolean) {
        emptyView?.visibility = if (isEmpty) View.VISIBLE else View.GONE
        list?.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private fun isRowSelected(simperiumKey: String): Boolean =
        actionMode != null && selectedKeys.contains(simperiumKey)

    private fun isRowTwoPaneActive(simperiumKey: String): Boolean =
        actionMode == null && activateOnItemClickEnabled && simperiumKey == activatedNoteId

    private fun submitAdapterRows() {
        if (!::mNotesAdapter.isInitialized) {
            return
        }

        val config = NoteListDisplayConfig(
            // A search with nothing typed is the normal list, and looks like it.
            ::mViewModel.isInitialized && mViewModel.isSearching && !currentRequest?.rawSearch.isNullOrBlank(),
            renderedSearchSnapshot,
            isCondensedNoteList,
            titleFontSize,
            previewFontSize,
            sortOrder,
        )

        val isMultiSelect = actionMode != null
        val rows = currentItems.map { item ->
            val isSelected = isRowSelected(item.simperiumKey)
            val isTwoPaneActive = isRowTwoPaneActive(item.simperiumKey)
            NoteListRow(
                item = item,
                displayConfig = config,
                isActivated = isSelected || isTwoPaneActive,
                isPendingSync = markedNoteKeys.contains(item.simperiumKey),
                isInMultiSelectMode = isMultiSelect,
                isSelected = isSelected,
                isTwoPaneActive = isTwoPaneActive,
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

    // Whether [request] reads another list than the one shown. A renamed tag's list is still the same one.
    private fun isAnotherList(request: NoteSearchRequest): Boolean {
        val shown = shownRequest ?: return false
        val isRenamed = request.filter == renamedTag && shown.filter == renamedFrom &&
            shown.copy(filter = request.filter) == request
        return !isRenamed && shown != request
    }

    // A RecyclerView follows its first row, so notes that arrive or move above it would be out of sight. Runs once the
    // rows are in, as a newer submit drops an older one's callback, and before they are laid out, so the list still
    // tells where it is.
    private fun keepListAtTop() {
        val recyclerView = list ?: return
        val request = currentRequest ?: return
        val isAnother = isAnotherList(request)
        if (request.filter == renamedTag) {
            renamedTag = null
        }
        shownRequest = request

        if (isAnother) {
            // Another list starts at its top, or at the note a link asked for.
            val linked = currentItems.indexOfFirst { it.simperiumKey == noteToShow }
            noteToShow = null
            // With an offset, as a row left part way by a scroll in the old list would otherwise stay there.
            recyclerView.stopScroll()
            (recyclerView.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(linked.coerceAtLeast(0), 0)
        } else if (recyclerView.isRestingAtTop()) {
            // Not the view's own scrollToPosition, which also flashes the scrollbar.
            recyclerView.layoutManager?.scrollToPosition(0)
        } else {
            recyclerView.holdPlaceWhenFirstRowMovesAway()
        }
    }

    // The layout follows its first row wherever that goes. When that row moved away, up or down past the next one,
    // hold the first one that stayed, so the rows in sight don't jump after it.
    private fun RecyclerView.holdPlaceWhenFirstRowMovesAway() {
        val manager = layoutManager as LinearLayoutManager
        if (manager.isSmoothScrolling) return
        val rows = (0 until manager.childCount).map { manager.getChildAt(it)!! }
            .filter { getChildAdapterPosition(it) != RecyclerView.NO_POSITION }
        // How far a row is going, with the changes not yet laid out.
        fun move(row: View) = getChildAdapterPosition(row) - getChildLayoutPosition(row)
        val first = rows.firstOrNull() ?: return
        val anchor = when {
            move(first) < 0 -> rows.firstOrNull { move(it) >= 0 }
            // The next row stayed if it moved up by the one place that the first row left. A note that left for the
            // top moves further, and notes added above move the next row down.
            move(first) > 0 -> rows.getOrNull(1)?.takeIf { move(it) == -1 }
            else -> null
        } ?: return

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

    @JvmOverloads
    fun createNewNote(title: String, label: String, extraTags: List<String> = emptyList()) {
        if (!isAdded) {
            return
        }

        addNote(title, extraTags)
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
    fun onSelectedTagRenamed(filter: NoteFilter, previousName: String?) {
        val previous = previousName?.let(NoteFilter::InTag)
        // Renamed again before its list came, it is still the first name's rows that show.
        if (previous != renamedTag || currentRequest?.filter != renamedFrom) {
            renamedFrom = previous
        }
        renamedTag = filter
    }

    // A search narrowed to a tag follows it to its new name, or widens when it is gone.
    fun onTagsChangedInSearch(names: List<String>, previousName: String?, selected: NoteFilter) {
        if (!::mViewModel.isInitialized || !mViewModel.isSearching) {
            return
        }
        val scope = mViewModel.activeSearchFilter
        if (scope is NoteFilter.InTag && scope.tagName !in names) {
            // A link can have moved the selection elsewhere while the search stayed on its tag.
            val isRenamed = scope.tagName == previousName && selected is NoteFilter.InTag
            mViewModel.setSearchScope(if (isRenamed) selected else NoteFilter.AllNotes)
            hideEmptyViewOfAnotherList(mViewModel.activeSearchFilter, mViewModel.searchString)
        }
        renderSearchChips()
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

    /** [isRecheck] when the screen asks again, just after resuming, for the list it asked for as it resumed. */
    @JvmOverloads
    fun refreshList(fromNav: Boolean = false, isRecheck: Boolean = false) {
        // Detached-refresh contract, pinned by NoteListFragmentLifecycleTest: schedule nothing,
        // throw nothing. The guard must run before any view model access because a never-attached
        // fragment has no view model at all.
        val fragmentContext = context ?: return

        val activity = getActivity()
        if (activity !is NotesActivity || RestoredNotes.isAwaitingSignIn(fragmentContext)) {
            return
        }

        val filter = activity.selectedTag.getFilter()
        // Once is enough: another read of the same list would follow the first, which for a long one takes seconds.
        // What changes in the meantime reaches the screen by itself.
        if (isRecheck && filter == mViewModel.filter) {
            return
        }
        // The title already names the new list, so what the list or search left behind shows would read as its own.
        val shown = mViewModel.noteList.value?.request
        if (mViewModel.isSearching) {
            hideEmptyViewOfAnotherList(mViewModel.activeSearchFilter, mViewModel.searchString)
        } else if (shown != null) {
            if (isLeftBehind(shown, filter)) {
                // At once, as "no notes" is wrong until the new list says so. Rows stay for a list read at once.
                emptyView?.visibility = View.GONE
                loadingView?.postDelayed(showLoading, LOADING_DELAY_MILLIS)
            } else if (shown == currentRequest && shown.filter == filter) {
                // Back at the list whose rows these are, before another one was read.
                showListAgain()
                returnFocus()
            }
        }
        mViewModel.refreshList(filter, fromNav)

        if (!fromNav) {
            WidgetUtils.updateNoteWidgets(fragmentContext.applicationContext)
        }
    }

    // The empty view of another list, or of a search since cleared, would say that the one about to be read has no
    // notes. It stays while one search text is typed into another.
    private fun hideEmptyViewOfAnotherList(filter: NoteFilter, search: String?) {
        val shown = mViewModel.noteList.value?.request
        if (emptyView?.visibility == View.VISIBLE &&
            (shown?.filter != filter || search.isNullOrBlank() && !shown?.rawSearch.isNullOrBlank())
        ) {
            emptyView?.visibility = View.GONE
            loadingView?.postDelayed(showLoading, LOADING_DELAY_MILLIS)
        }
    }

    // Whether [shown] is a search or another list than [filter]'s. A renamed tag's list is still the same one, but
    // only while it has rows: that an empty one has none says nothing about the tag it may have been merged into.
    private fun isLeftBehind(shown: NoteSearchRequest, filter: NoteFilter): Boolean {
        if (!shown.rawSearch.isNullOrBlank()) {
            return true
        }
        val isRenamed = filter == renamedTag && shown.filter == renamedFrom && currentItems.isNotEmpty()
        return !isRenamed && shown.filter != filter
    }

    fun refreshListFromNavSelect() {
        refreshList(true)
    }

    @JvmOverloads
    fun addNote(title: String, extraTags: List<String> = emptyList()) {
        val notesActivity = requireActivity() as NotesActivity
        // The new note opens a moment later, and the list must not open another one before that.
        notesActivity.endListPick()
        notesActivity.replaceLinkedNoteRead(null)

        if (!DisplayUtils.isTwoPane(notesActivity)) {
            notesActivity.muteNoteChanges()
        }

        val note = notesBucket.newObject()
        note.content = title
        note.creationDate = Calendar.getInstance()
        note.modificationDate = note.creationDate
        note.isMarkdownEnabled = PrefUtils.getBoolPref(getActivity(), PrefUtils.PREF_MARKDOWN_ENABLED, false)

        // Tag the note only when a custom tag is selected, or the search is narrowed to one. Go by
        // the filter, not the display name, so a custom tag named like "Trash" or "All Notes" is
        // still applied.
        val searchScope = if (::mViewModel.isInitialized) mViewModel.activeSearchFilter else NoteFilter.AllNotes
        val activeFilter = searchScope as? NoteFilter.InTag ?: notesActivity.selectedTag.getFilter()
        if (activeFilter is NoteFilter.InTag) {
            note.setTagString(activeFilter.tagName)
        }
        for (tag in extraTags) {
            if (tag.isNotBlank()) {
                note.addTag(tag)
            }
        }

        note.save()

        if (DisplayUtils.isTwoPane(notesActivity)) {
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
        mViewModel.searchNotes(searchString, isSubmit)
        // After this message of the main loop, in which a rebuilt menu empties the old search box and fills the new.
        emptyView?.post {
            // Once the search is closed the empty view can already be the one of the list below.
            if (mViewModel.isSearching) {
                hideEmptyViewOfAnotherList(mViewModel.activeSearchFilter, mViewModel.searchString)
            }
        }
        renderSearchChips()
    }

    fun clearSearch() {
        mViewModel.stopSearching()
        currentSuggestions = emptyList()
        renderSearchChips()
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

        fun onNotesRestored(noteIds: List<String>) {}
    }

    private fun showPopupMenuAtPosition(view: View, noteItem: NoteListItem) {
        val context = view.context
        if (context == null) {
            return
        }

        val popup = PopupMenu(context, view, Gravity.END)
        popup.menuInflater.inflate(R.menu.bulk_edit, popup.menu)

        if (noteItem.isDeleted) {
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
        private const val MAX_TAG_CHIPS = 20
        private const val LONG_LIST_ROWS = 500
        private const val LOADING_DELAY_MILLIS = 500L
        private const val AWAITING_ACCESSIBILITY_FOCUS = "awaiting-accessibility-focus"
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
