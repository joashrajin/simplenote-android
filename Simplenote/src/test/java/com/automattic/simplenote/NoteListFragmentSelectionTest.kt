package com.automattic.simplenote

import android.content.DialogInterface
import android.os.Bundle
import android.os.Looper
import android.view.ActionMode
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.widget.Button
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.MutableLiveData
import androidx.recyclerview.widget.RecyclerView
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.UndoBarController
import com.automattic.simplenote.viewmodels.NoteListUpdate
import com.automattic.simplenote.viewmodels.NoteListViewModel
import dagger.hilt.android.internal.managers.ActivityComponentManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.internal.GeneratedComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.Executor

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteListFragmentSelectionTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun phoneTapForwardsMatchOffsetsWithoutStickyActivation() {
        val (activity, fragment) = launchFragment()
        val item = NoteListItem(
            simperiumKey = "n1",
            title = "Search Hit",
            contentPreview = "Body",
            matchOffsets = "0 0 7 3",
            hasMatchColumns = true,
            isMarkdownEnabled = true,
            isPreviewEnabled = false,
        )
        deliverNotes(fragment, listOf(item), searchSnapshot = "Hit")

        fragment.onNoteClick(item, 0)
        idle()

        assertEquals(1, activity.selectedNotes.size)
        val event = activity.selectedNotes.single()
        assertEquals("n1", event.noteId)
        assertEquals("0 0 7 3", event.matchOffsets)
        assertTrue(event.isMarkdownEnabled)
        assertFalse(event.isPreviewEnabled)
        assertFalse("Phone tap must not leave row activated", fragment.mNotesAdapter.currentList.single().isActivated)
    }

    @Test
    fun tabletSingleSelectActivatesOnlyTheSelectedRow() {
        val (_, fragment) = launchFragment()
        val first = NoteListItem(simperiumKey = "a", title = "First", contentPreview = "")
        val second = NoteListItem(simperiumKey = "b", title = "Second", contentPreview = "")
        fragment.setActivateOnItemClick(true)
        deliverNotes(fragment, listOf(first, second))

        fragment.onNoteClick(first, 0)
        idle()
        assertEquals(listOf(true, false), fragment.mNotesAdapter.currentList.map { it.isActivated })

        fragment.onNoteClick(second, 1)
        idle()
        assertEquals(listOf(false, true), fragment.mNotesAdapter.currentList.map { it.isActivated })

        fragment.clearActivatedNote()
        idle()
        assertEquals(listOf(false, false), fragment.mNotesAdapter.currentList.map { it.isActivated })
    }

    @Test
    fun actionModeSelectionIsKeyedBySimperiumKeyAcrossListReordersAndFinishesWhenEmpty() {
        val (activity, fragment) = launchFragment()
        val a = NoteListItem(simperiumKey = "key-a", title = "Alpha", contentPreview = "")
        val b = NoteListItem(simperiumKey = "key-b", title = "Beta", contentPreview = "")
        val c = NoteListItem(simperiumKey = "key-c", title = "Gamma", contentPreview = "")
        deliverNotes(fragment, listOf(a, b, c))

        assertTrue(fragment.onNoteLongClick(b, 1))
        idle()
        assertTrue(fragment.isInActionMode)
        assertEquals(setOf("key-b"), fragment.selectedNoteKeys)
        assertEquals(listOf(false, true, false), fragment.mNotesAdapter.currentList.map { it.isActivated })
        val actionMode = requireNotNull(activity.activeActionMode)
        assertEquals(
            activity.resources.getQuantityString(R.plurals.selected_notes, 1, 1),
            actionMode.title.toString(),
        )

        // Reorder rows while in ActionMode: selection must stay on key-b, not position 1.
        deliverNotes(fragment, listOf(c, a, b))
        assertEquals(setOf("key-b"), fragment.selectedNoteKeys)
        assertEquals(listOf(false, false, true), fragment.mNotesAdapter.currentList.map { it.isActivated })

        // Tapping another row adds it to the ActionMode selection instead of opening the editor.
        fragment.onNoteClick(c, 0)
        idle()
        assertEquals(0, activity.selectedNotes.size)
        assertEquals(setOf("key-b", "key-c"), fragment.selectedNoteKeys)
        assertEquals(listOf(true, false, true), fragment.mNotesAdapter.currentList.map { it.isActivated })
        assertEquals(
            activity.resources.getQuantityString(R.plurals.selected_notes, 2, 2),
            actionMode.title.toString(),
        )

        // Deselecting all items finishes ActionMode and clears activation.
        fragment.onNoteClick(b, 2)
        fragment.onNoteClick(c, 0)
        idle()
        assertFalse(fragment.isInActionMode)
        assertEquals(1, activity.actionModeDestroyedCount)
        assertTrue(fragment.selectedNoteKeys.isEmpty())
        assertEquals(listOf(false, false, false), fragment.mNotesAdapter.currentList.map { it.isActivated })
    }

    @Test
    fun eachSelectionTapComparesTheRowsOnce() {
        var comparisons = 0
        NoteListAdapter.setDiffExecutorForTesting(
            Executor { comparison ->
                comparisons++
                comparison.run()
            }
        )
        val (_, fragment) = launchFragment()
        val a = NoteListItem(simperiumKey = "a", title = "Alpha", contentPreview = "")
        val b = NoteListItem(simperiumKey = "b", title = "Beta", contentPreview = "")
        deliverNotes(fragment, listOf(a, b))

        comparisons = 0
        assertTrue(fragment.onNoteLongClick(a, 0))
        idle()
        assertEquals(1, comparisons)

        comparisons = 0
        fragment.onNoteClick(b, 1)
        idle()
        assertEquals(1, comparisons)
    }

    @Test
    fun trashActionModeHidesPinAndLinkAndShowsRestoreAndDeletePermanently() {
        val (activity, fragment) = launchFragment()
        val first = NoteListItem(simperiumKey = "t1", title = "Deleted 1", contentPreview = "", isDeleted = true)
        val second = NoteListItem(simperiumKey = "t2", title = "Deleted 2", contentPreview = "", isDeleted = true)
        deliverNotes(fragment, listOf(first, second))

        assertTrue(fragment.onNoteLongClick(first, 0))
        idle()

        val actionMode = requireNotNull(activity.activeActionMode)
        val menu = actionMode.menu
        assertFalse(menu.findItem(R.id.menu_pin).isVisible)
        assertFalse(menu.findItem(R.id.menu_link).isVisible)
        assertTrue(menu.findItem(R.id.menu_trash).isVisible)
        assertEquals(activity.getString(R.string.restore), menu.findItem(R.id.menu_trash).title)
        assertTrue(menu.findItem(R.id.menu_delete).isVisible)

        // Single-note Delete Permanently opens confirmation dialog with singular message.
        assertTrue(fragment.onActionItemClicked(actionMode, menu.findItem(R.id.menu_delete)))
        idle()
        val singleDialog = ShadowDialog.getLatestDialog() as? AlertDialog
        assertNotNull(singleDialog)
        assertEquals(
            activity.getString(R.string.delete_dialog_message),
            singleDialog!!.findViewById<TextView>(android.R.id.message)?.text?.toString(),
        )
        singleDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        idle()

        // Selecting a second trashed note shows the plural message on Delete Permanently.
        fragment.onNoteClick(second, 1)
        idle()
        assertTrue(fragment.onActionItemClicked(actionMode, menu.findItem(R.id.menu_delete)))
        idle()
        val multiDialog = ShadowDialog.getLatestDialog() as? AlertDialog
        assertNotNull(multiDialog)
        assertEquals(
            activity.resources.getQuantityString(R.plurals.delete_notes_dialog_message, 2, 2),
            multiDialog!!.findViewById<TextView>(android.R.id.message)?.text?.toString(),
        )
        multiDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        assertFalse(fragment.isInActionMode)
    }

    @Test
    fun deletePermanentlyIsOfferedOnlyWhenEverySelectedNoteIsInTheTrash() {
        val (activity, fragment) = launchFragment()
        val trashed = NoteListItem(simperiumKey = "t1", title = "Deleted", contentPreview = "", isDeleted = true)
        val kept = NoteListItem(simperiumKey = "k1", title = "Kept", contentPreview = "")
        deliverNotes(fragment, listOf(trashed, kept))
        assertTrue(fragment.onNoteLongClick(trashed, 0))
        idle()
        val menu = requireNotNull(activity.activeActionMode).menu
        assertTrue(menu.findItem(R.id.menu_delete).isVisible)

        fragment.onNoteClick(kept, 1)
        idle()

        assertFalse(menu.findItem(R.id.menu_delete).isVisible)
        assertEquals(activity.getString(R.string.trash), menu.findItem(R.id.menu_trash).title)
        assertFalse(menu.findItem(R.id.menu_pin).isVisible)
        assertFalse(menu.findItem(R.id.menu_link).isVisible)

        // "Trash" moves the note that is not there yet, and restores nothing.
        val calls = recordTrashCalls(fragment)
        val actionMode = requireNotNull(activity.activeActionMode)
        fragment.onActionItemClicked(actionMode, menu.findItem(R.id.menu_trash))
        idle()

        assertEquals(listOf(listOf("k1") to true, emptyList<String>() to false), calls)
    }

    @Test
    fun mixedPinSelectionShowsPinToTopAndPinsOnlyUnpinnedNotes() {
        val (activity, fragment) = launchFragment()
        val pinned = NoteListItem(simperiumKey = "p1", title = "Pinned", contentPreview = "", isPinned = true)
        val unpinned1 = NoteListItem(simperiumKey = "u1", title = "Unpinned 1", contentPreview = "", isPinned = false)
        val unpinned2 = NoteListItem(simperiumKey = "u2", title = "Unpinned 2", contentPreview = "", isPinned = false)
        deliverNotes(fragment, listOf(pinned, unpinned1, unpinned2))

        assertTrue(fragment.onNoteLongClick(pinned, 0))
        fragment.onNoteClick(unpinned1, 1)
        fragment.onNoteClick(unpinned2, 2)
        idle()

        val actionMode = requireNotNull(activity.activeActionMode)
        val pinItem = requireNotNull(actionMode.menu.findItem(R.id.menu_pin))
        assertTrue(pinItem.isVisible)
        assertEquals(activity.getString(R.string.pin_to_top), pinItem.title)
        assertNotNull(pinItem.icon)

        val calls = recordPinCalls(fragment)
        assertTrue(fragment.onActionItemClicked(actionMode, pinItem))
        idle()

        assertEquals(listOf(listOf("u1", "u2") to true, emptyList<String>() to false), calls)
        assertFalse(fragment.isInActionMode)
    }

    @Test
    fun allPinnedSelectionShowsUnpinFromTopAndUnpinsAllSelectedNotes() {
        val (activity, fragment) = launchFragment()
        val pinned1 = NoteListItem(simperiumKey = "p1", title = "Pinned 1", contentPreview = "", isPinned = true)
        val pinned2 = NoteListItem(simperiumKey = "p2", title = "Pinned 2", contentPreview = "", isPinned = true)
        val unpinned = NoteListItem(simperiumKey = "u1", title = "Unpinned", contentPreview = "", isPinned = false)
        deliverNotes(fragment, listOf(pinned1, pinned2, unpinned))

        assertTrue(fragment.onNoteLongClick(pinned1, 0))
        fragment.onNoteClick(pinned2, 1)
        idle()

        val actionMode = requireNotNull(activity.activeActionMode)
        val pinItem = requireNotNull(actionMode.menu.findItem(R.id.menu_pin))
        assertTrue(pinItem.isVisible)
        assertEquals(activity.getString(R.string.unpin_from_top), pinItem.title)
        assertNotNull(pinItem.icon)

        val calls = recordPinCalls(fragment)
        assertTrue(fragment.onActionItemClicked(actionMode, pinItem))
        idle()

        assertEquals(listOf(emptyList<String>() to true, listOf("p1", "p2") to false), calls)
        assertFalse(fragment.isInActionMode)
    }

    @Test
    fun actionModeRestoresSurvivingSelectionAfterViewRecreation() {
        val (activity, fragment) = launchFragment()
        val a = NoteListItem(simperiumKey = "a", title = "Alpha", contentPreview = "")
        val b = NoteListItem(simperiumKey = "b", title = "Beta", contentPreview = "")
        val c = NoteListItem(simperiumKey = "c", title = "Gamma", contentPreview = "")
        deliverNotes(fragment, listOf(a, b, c))

        assertTrue(fragment.onNoteLongClick(a, 0))
        fragment.onNoteClick(b, 1)
        fragment.onNoteClick(c, 2)
        idle()
        assertEquals(setOf("a", "b", "c"), fragment.selectedNoteKeys)

        // Detach and reattach destroys and recreates the Fragment view while keeping the ViewModel.
        activity.supportFragmentManager.beginTransaction().detach(fragment).commitNow()
        idle()
        assertFalse(fragment.isInActionMode)
        assertEquals(setOf("a", "b", "c"), fragment.selectedNoteKeys)

        activity.supportFragmentManager.beginTransaction().attach(fragment).commitNow()
        idle()
        // Deliver an updated list where note "b" is no longer present.
        deliverNotes(fragment, listOf(a, c))

        assertTrue(fragment.isInActionMode)
        assertEquals(setOf("a", "c"), fragment.selectedNoteKeys)
        assertEquals(listOf(true, true), fragment.mNotesAdapter.currentList.map { it.isActivated })
        val restoredMode = requireNotNull(activity.activeActionMode)
        assertEquals(
            activity.resources.getQuantityString(R.plurals.selected_notes, 2, 2),
            restoredMode.title.toString(),
        )
    }

    @Test
    fun actionModeSurvivesActivityRecreationWithSavedState() {
        val controller = Robolectric.buildActivity(TestNoteListHostActivity::class.java).setup()
        val activity = controller.get()
        val fragment = NoteListFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "note_list")
            .commitNow()
        idle()

        val a = NoteListItem(simperiumKey = "a", title = "Alpha", contentPreview = "")
        val b = NoteListItem(simperiumKey = "b", title = "Beta", contentPreview = "")
        deliverNotes(fragment, listOf(a, b))
        assertTrue(fragment.onNoteLongClick(a, 0))
        fragment.onNoteClick(b, 1)
        idle()

        controller.recreate()
        idle()

        val recreatedActivity = controller.get()
        val recreatedFragment = recreatedActivity.supportFragmentManager
            .findFragmentByTag("note_list") as NoteListFragment
        deliverNotes(recreatedFragment, listOf(a, b))

        assertTrue(recreatedFragment.isInActionMode)
        assertEquals(setOf("a", "b"), recreatedFragment.selectedNoteKeys)
        assertEquals(listOf(true, true), recreatedFragment.mNotesAdapter.currentList.map { it.isActivated })
        val restoredMode = requireNotNull(recreatedActivity.activeActionMode)
        assertEquals(
            recreatedActivity.resources.getQuantityString(R.plurals.selected_notes, 2, 2),
            restoredMode.title.toString(),
        )
    }

    @Test
    fun bulkRestoreFromTrashTriggersUndoFeedbackWithPluralizedCopy() {
        val (activity, fragment) = launchFragment()
        val t1 = NoteListItem(simperiumKey = "t1", title = "Trashed 1", contentPreview = "", isDeleted = true)
        val t2 = NoteListItem(simperiumKey = "t2", title = "Trashed 2", contentPreview = "", isDeleted = true)
        val t3 = NoteListItem(simperiumKey = "t3", title = "Trashed 3", contentPreview = "", isDeleted = true)
        deliverNotes(fragment, listOf(t1, t2, t3))

        assertTrue(fragment.onNoteLongClick(t1, 0))
        fragment.onNoteClick(t2, 1)
        fragment.onNoteClick(t3, 2)
        idle()

        val calls = recordTrashCalls(fragment)
        val actionMode = requireNotNull(activity.activeActionMode)
        val restoreItem = requireNotNull(actionMode.menu.findItem(R.id.menu_trash))
        assertEquals(activity.getString(R.string.restore), restoreItem.title)
        assertTrue(fragment.onActionItemClicked(actionMode, restoreItem))
        idle()

        assertEquals(listOf(emptyList<String>() to true, listOf("t1", "t2", "t3") to false), calls)
        assertEquals(listOf(listOf("t1", "t2", "t3")), activity.restoredNoteBatches)
        assertEquals(
            "1 note restored",
            activity.resources.getQuantityString(R.plurals.restored_notes, 1, 1),
        )
        assertEquals(
            "3 notes restored",
            activity.resources.getQuantityString(R.plurals.restored_notes, 3, 3),
        )
        assertEquals(UndoBarController.UndoAction.TRASH_RESTORED, activity.lastUndoAction)
        assertFalse(fragment.isInActionMode)
    }

    private fun recordPinCalls(fragment: NoteListFragment): List<Pair<List<String>, Boolean>> {
        val viewModel: NoteListViewModel = ReflectionHelpers.getField(fragment, "mViewModel")
        val real: NotesRepository = ReflectionHelpers.getField(viewModel, "notesRepository")
        val calls = mutableListOf<Pair<List<String>, Boolean>>()
        val recording = object : NotesRepository by real {
            override suspend fun setPinned(keys: List<String>, pinned: Boolean): List<Note> {
                calls.add(keys.toList() to pinned)
                return emptyList()
            }
        }
        ReflectionHelpers.setField(viewModel, "notesRepository", recording)
        return calls
    }

    private fun recordTrashCalls(fragment: NoteListFragment): List<Pair<List<String>, Boolean>> {
        val viewModel: NoteListViewModel = ReflectionHelpers.getField(fragment, "mViewModel")
        val real: NotesRepository = ReflectionHelpers.getField(viewModel, "notesRepository")
        val calls = mutableListOf<Pair<List<String>, Boolean>>()
        val recording = object : NotesRepository by real {
            override suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note> {
                calls.add(keys.toList() to trashed)
                return emptyList()
            }
        }
        ReflectionHelpers.setField(viewModel, "notesRepository", recording)
        return calls
    }

    @Test
    @Config(qualifiers = "ru")
    fun theDeleteConfirmationCountsOneNoteInRussian() = assertConfirmationFor(1)

    @Test
    @Config(qualifiers = "ru")
    fun theDeleteConfirmationCountsTwoNotesInRussian() = assertConfirmationFor(2)

    @Test
    @Config(qualifiers = "ru")
    fun theDeleteConfirmationCountsFiveNotesInRussian() = assertConfirmationFor(5)

    // Russian uses the "one" form for 21 too.
    @Test
    @Config(qualifiers = "ru")
    fun theDeleteConfirmationCountsTwentyOneNotesInRussian() = assertConfirmationFor(21)

    private fun assertConfirmationFor(count: Int) {
        val (activity, fragment) = launchFragment()
        val notes = (1..count).map {
            NoteListItem(simperiumKey = "t$it", title = "Deleted $it", contentPreview = "", isDeleted = true)
        }
        deliverNotes(fragment, notes)
        assertTrue(fragment.onNoteLongClick(notes.first(), 0))
        notes.drop(1).forEachIndexed { index, note -> fragment.onNoteClick(note, index + 1) }
        idle()

        val actionMode = requireNotNull(activity.activeActionMode)
        assertTrue(fragment.onActionItemClicked(actionMode, actionMode.menu.findItem(R.id.menu_delete)))
        idle()

        val expected = if (count == 1) {
            activity.getString(R.string.delete_dialog_message)
        } else {
            "Do you want to permanently delete the selected notes ($count)? This action cannot be undone."
        }
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(expected, dialog.findViewById<TextView>(android.R.id.message)?.text?.toString())
    }

    @Test
    fun emptyStateUpdatesEvenOnStickyRedeliveryWhenSideEffectsAreAlreadyConsumed() {
        val (_, fragment) = launchFragment()
        val stickyEmptyUpdate = NoteListUpdate(emptyList(), null, isFromNavSelect = false)
        assertTrue(stickyEmptyUpdate.consumeSideEffects())

        postNoteListUpdate(fragment, stickyEmptyUpdate)
        idle()

        val root = fragment.requireView()
        assertEquals(View.VISIBLE, root.findViewById<View>(android.R.id.empty).visibility)
        assertEquals(View.GONE, root.findViewById<RecyclerView>(android.R.id.list).visibility)

        val nonEmptyUpdate = NoteListUpdate(
            listOf(NoteListItem(simperiumKey = "n1", title = "Back", contentPreview = "")),
            null,
            isFromNavSelect = false,
        )
        assertTrue(nonEmptyUpdate.consumeSideEffects())
        postNoteListUpdate(fragment, nonEmptyUpdate)
        idle()

        assertEquals(View.GONE, root.findViewById<View>(android.R.id.empty).visibility)
        assertEquals(View.VISIBLE, root.findViewById<RecyclerView>(android.R.id.list).visibility)
    }

    @Test
    fun actionModeCopyLinkCopiesSelectedLinksAndFinishesActionMode() {
        val (activity, fragment) = launchFragment()
        val first = NoteListItem(simperiumKey = "k1", title = "First Note", contentPreview = "")
        val second = NoteListItem(simperiumKey = "k2", title = "Second Note", contentPreview = "")
        deliverNotes(fragment, listOf(first, second))

        assertTrue(fragment.onNoteLongClick(first, 0))
        fragment.onNoteClick(second, 1)
        idle()

        val mode = requireNotNull(activity.activeActionMode)
        val linkItem = requireNotNull(mode.menu.findItem(R.id.menu_link))
        assertTrue(fragment.onActionItemClicked(mode, linkItem))
        idle()

        assertFalse(fragment.isInActionMode)
        assertTrue(fragment.selectedNoteKeys.isEmpty())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun tabletNavSelectSelectsFirstNoteViaSubmitListCommitCallback() {
        val (activity, fragment) = launchFragment()
        val first = NoteListItem(
            simperiumKey = "first-note",
            title = "First",
            contentPreview = "Preview",
            isMarkdownEnabled = true,
            isPreviewEnabled = true,
        )
        val second = NoteListItem(simperiumKey = "second-note", title = "Second", contentPreview = "")

        deliverNotes(fragment, listOf(first, second), fromNavSelect = true)

        assertEquals(1, activity.selectedNotes.size)
        val selected = activity.selectedNotes.single()
        assertEquals("first-note", selected.noteId)
        assertNull(selected.matchOffsets)
        assertTrue(selected.isMarkdownEnabled)
        assertTrue(selected.isPreviewEnabled)
        assertNotNull(fragment.mNotesAdapter.currentList.firstOrNull { it.item.simperiumKey == "first-note" })
    }

    @Test
    fun emptyStateCtaReportsButtonRoleToAccessibility() {
        val (_, fragment) = launchFragment()
        fragment.setEmptyListButton("Create a new note")
        idle()

        val button = fragment.requireView().findViewById<TextView>(R.id.button)
        val info = AccessibilityNodeInfoCompat.obtain()
        ViewCompat.onInitializeAccessibilityNodeInfo(button, info)

        assertEquals(View.VISIBLE, button.visibility)
        assertEquals(Button::class.java.name, info.className?.toString())
    }

    @Test
    fun multiSelectAndTwoPaneActiveStatesAreSeparatedOnSubmittedRows() {
        val (_, fragment) = launchFragment()
        val first = NoteListItem(simperiumKey = "a", title = "First", contentPreview = "")
        val second = NoteListItem(simperiumKey = "b", title = "Second", contentPreview = "")
        fragment.setActivateOnItemClick(true)
        deliverNotes(fragment, listOf(first, second))

        fragment.onNoteClick(first, 0)
        idle()
        val twoPaneRows = fragment.mNotesAdapter.currentList
        assertFalse(twoPaneRows[0].isInMultiSelectMode)
        assertFalse(twoPaneRows[0].isSelected)
        assertTrue(twoPaneRows[0].isTwoPaneActive)
        assertFalse(twoPaneRows[1].isTwoPaneActive)

        assertTrue(fragment.onNoteLongClick(second, 1))
        idle()
        val multiSelectRows = fragment.mNotesAdapter.currentList
        assertTrue(multiSelectRows[0].isInMultiSelectMode)
        assertFalse(multiSelectRows[0].isSelected)
        assertFalse(multiSelectRows[0].isTwoPaneActive)
        assertTrue(multiSelectRows[1].isInMultiSelectMode)
        assertTrue(multiSelectRows[1].isSelected)
        assertFalse(multiSelectRows[1].isTwoPaneActive)
    }

    private fun launchFragment(): Pair<TestNoteListHostActivity, NoteListFragment> {
        val activity = Robolectric.buildActivity(TestNoteListHostActivity::class.java).setup().get()
        val fragment = NoteListFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        idle()
        return activity to fragment
    }

    private fun deliverNotes(
        fragment: NoteListFragment,
        items: List<NoteListItem>,
        searchSnapshot: String? = null,
        fromNavSelect: Boolean = false,
    ) {
        postNoteListUpdate(fragment, NoteListUpdate(items, searchSnapshot, fromNavSelect))
        idle()
    }

    @Suppress("UNCHECKED_CAST")
    private fun postNoteListUpdate(fragment: NoteListFragment, update: NoteListUpdate) {
        val vmField = NoteListFragment::class.java.getDeclaredField("mViewModel").apply { isAccessible = true }
        val viewModel = vmField.get(fragment) as NoteListViewModel
        val liveDataField = NoteListViewModel::class.java.getDeclaredField("_noteList").apply { isAccessible = true }
        val liveData = liveDataField.get(viewModel) as MutableLiveData<NoteListUpdate>
        liveData.value = update
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    data class NoteSelectionEvent(
        val noteId: String,
        val matchOffsets: String?,
        val isMarkdownEnabled: Boolean,
        val isPreviewEnabled: Boolean,
    )

    class TestNoteListHostActivity :
        AppCompatActivity(),
        GeneratedComponentManagerHolder,
        NoteListFragment.Callbacks {

        private val componentManager by lazy { ActivityComponentManager(this) }
        val selectedNotes = mutableListOf<NoteSelectionEvent>()
        val restoredNoteBatches = mutableListOf<List<String>>()
        var lastUndoAction: UndoBarController.UndoAction? = null
        var actionModeCreatedCount = 0
        var actionModeDestroyedCount = 0
        var activeActionMode: FakeActionMode? = null

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Simplestyle)
            super.onCreate(savedInstanceState)
        }

        override fun componentManager(): GeneratedComponentManager<*> = componentManager

        override fun generatedComponent(): Any = componentManager.generatedComponent()

        override fun startActionMode(callback: ActionMode.Callback?): ActionMode? {
            if (callback == null) return null
            val menu = PopupMenu(this, window.decorView).menu
            val mode = FakeActionMode(menuInflater, menu, callback) {
                activeActionMode = null
            }
            if (!callback.onCreateActionMode(mode, menu)) {
                return null
            }
            callback.onPrepareActionMode(mode, menu)
            activeActionMode = mode
            return mode
        }

        override fun onActionModeCreated() {
            actionModeCreatedCount++
        }

        override fun onActionModeDestroyed() {
            actionModeDestroyedCount++
        }

        override fun onNoteSelected(
            noteID: String,
            matchOffsets: String?,
            isMarkdownEnabled: Boolean,
            isPreviewEnabled: Boolean,
        ) {
            selectedNotes.add(NoteSelectionEvent(noteID, matchOffsets, isMarkdownEnabled, isPreviewEnabled))
        }

        override fun onNotesRestored(noteIds: List<String>) {
            restoredNoteBatches.add(noteIds)
            val undoController = UndoBarController(null)
            undoController.deletedNoteIds = noteIds
            undoController.showUndoBar(
                findViewById(android.R.id.content),
                resources.getQuantityString(R.plurals.restored_notes, noteIds.size, noteIds.size),
                UndoBarController.UndoAction.TRASH_RESTORED,
            )
            lastUndoAction = undoController.undoAction
        }
    }

    class FakeActionMode(
        private val inflater: MenuInflater,
        private val menu: Menu,
        private val callback: ActionMode.Callback,
        private val onFinished: () -> Unit,
    ) : ActionMode() {
        private var currentTitle: CharSequence = ""
        private var currentSubtitle: CharSequence = ""
        private var customView: View? = null
        private var finished = false

        override fun setTitle(title: CharSequence?) {
            currentTitle = title ?: ""
        }

        override fun setTitle(resId: Int) {
            currentTitle = resId.toString()
        }

        override fun setSubtitle(subtitle: CharSequence?) {
            currentSubtitle = subtitle ?: ""
        }

        override fun setSubtitle(resId: Int) {
            currentSubtitle = resId.toString()
        }

        override fun setCustomView(view: View?) {
            customView = view
        }

        override fun invalidate() {
            callback.onPrepareActionMode(this, menu)
        }

        override fun finish() {
            if (!finished) {
                finished = true
                onFinished()
                callback.onDestroyActionMode(this)
            }
        }

        override fun getMenu(): Menu = menu

        override fun getTitle(): CharSequence = currentTitle

        override fun getSubtitle(): CharSequence = currentSubtitle

        override fun getCustomView(): View? = customView

        override fun getMenuInflater(): MenuInflater = inflater
    }
}
