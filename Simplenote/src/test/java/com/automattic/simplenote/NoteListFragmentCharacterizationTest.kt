package com.automattic.simplenote

import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.MutableLiveData
import androidx.recyclerview.widget.RecyclerView
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.viewmodels.NoteListUpdate
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.automattic.simplenote.widgets.RobotoRegularTextView
import dagger.hilt.android.internal.managers.ActivityComponentManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.internal.GeneratedComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * Characterization tests pinning NoteListFragment behavior that no existing unit test covers:
 * empty-list controls, list padding, divider visibility, the unmodifiable selection-key view,
 * the root-view accessor, the detached-fragment guards, activated-position handling, deferred
 * note selection, and the post-trash selection recovery paths.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteListFragmentCharacterizationTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val activityControllers = mutableListOf<ActivityController<TestHostActivity>>()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        activityControllers.asReversed().forEach { it.destroy() }
        activityControllers.clear()
    }

    @Test
    fun isLongClickableDefaultsToTrueAndToggles() {
        val (_, fragment) = launchFragment()
        assertTrue(fragment.isLongClickable())

        fragment.setLongClickable(false)
        assertFalse(fragment.isLongClickable())

        val item = NoteListItem(simperiumKey = "n1", title = "Note", contentPreview = "")
        assertFalse(fragment.onNoteLongClick(item, 0))

        fragment.setLongClickable(true)
        assertTrue(fragment.isLongClickable())
    }

    @Test
    fun emptyListButtonVisibilityAndTextFollowSetter() {
        val (_, fragment) = launchFragment()
        val button = emptyViewChild<RobotoRegularTextView>(fragment, R.id.button)

        fragment.setEmptyListButton("Create note")
        assertEquals(View.VISIBLE, button.visibility)
        assertEquals("Create note", button.text.toString())

        fragment.setEmptyListButton("")
        assertEquals(View.GONE, button.visibility)
    }

    @Test
    fun emptyListImageVisibilityFollowsResIdSentinel() {
        val (_, fragment) = launchFragment()
        val image = emptyViewChild<ImageView>(fragment, R.id.image)

        fragment.setEmptyListImage(R.drawable.ic_notes_24dp)
        assertEquals(View.VISIBLE, image.visibility)

        fragment.setEmptyListImage(-1)
        assertEquals(View.GONE, image.visibility)
    }

    @Test
    fun emptyListMessageIsApplied() {
        val (_, fragment) = launchFragment()
        val text = emptyViewChild<TextView>(fragment, R.id.text)

        fragment.setEmptyListMessage("Nothing here")
        assertEquals("Nothing here", text.text.toString())
    }

    @Test
    fun showListPaddingTogglesBottomPadding() {
        val (activity, fragment) = launchFragment()
        val list = fragment.requireView().findViewById<RecyclerView>(android.R.id.list)
        val expectedPadding = activity.resources
            .getDimension(R.dimen.note_list_item_padding_bottom_button)
            .toInt()

        fragment.showListPadding(false)
        assertEquals(0, list.paddingBottom)

        fragment.showListPadding(true)
        assertEquals(expectedPadding, list.paddingBottom)
    }

    @Test
    fun dividerVisibilityFollowsSetter() {
        val (_, fragment) = launchFragment()
        val divider = fragment.requireView().findViewById<View>(R.id.divider_line)

        fragment.setDividerVisible(true)
        assertEquals(View.VISIBLE, divider.visibility)

        fragment.setDividerVisible(false)
        assertEquals(View.GONE, divider.visibility)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun selectedNoteKeysViewIsUnmodifiable() {
        val (_, fragment) = launchFragment()
        val keys = fragment.selectedNoteKeys as MutableSet<String>
        try {
            keys.add("surprise")
            fail("selectedNoteKeys must be an unmodifiable view")
        } catch (expected: UnsupportedOperationException) {
            // Pinned contract.
        }
        assertTrue(keys.isEmpty())
    }

    @Test
    fun getRootViewIsTheListRoot() {
        val (_, fragment) = launchFragment()
        assertEquals(
            fragment.requireView().findViewById<View>(R.id.list_root),
            fragment.rootView,
        )
    }

    @Test
    fun onNoteClickAndLongClickIgnoredWhenDetached() {
        val (activity, fragment) = launchFragment()
        activity.supportFragmentManager.beginTransaction().remove(fragment).commitNow()
        idle()

        val item = NoteListItem(simperiumKey = "n1", title = "Note", contentPreview = "")
        fragment.onNoteClick(item, 0)
        assertFalse(fragment.onNoteLongClick(item, 0))
        assertTrue(activity.selectedNotes.isEmpty())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun setActivatedPositionActivatesRowAndReportsPosition() {
        val (_, fragment) = launchFragment()
        assertTrue(fragment.selectedNotesPositions.isEmpty())

        deliverNotes(fragment, notes("key-a", "key-b", "key-c"))
        fragment.setActivatedPosition(1)
        idle()
        assertEquals(
            listOf(false, true, false),
            fragment.mNotesAdapter.currentList.map { fragment.mNotesAdapter.isKeyActivated(it.item.simperiumKey) },
        )
        assertEquals(listOf(1), fragment.selectedNotesPositions)

        fragment.setActivatedPosition(RecyclerView.NO_POSITION)
        idle()
        assertEquals(
            listOf(false, false, false),
            fragment.mNotesAdapter.currentList.map { fragment.mNotesAdapter.isKeyActivated(it.item.simperiumKey) },
        )
        assertTrue(fragment.selectedNotesPositions.isEmpty())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun setNoteSelectedActivatesKnownNote() {
        val (_, fragment) = launchFragment()
        deliverNotes(fragment, notes("key-a", "key-b"))

        fragment.setNoteSelected("key-b")
        idle()
        assertEquals(
            listOf(false, true),
            fragment.mNotesAdapter.currentList.map { fragment.mNotesAdapter.isKeyActivated(it.item.simperiumKey) },
        )
        assertEquals(listOf(1), fragment.selectedNotesPositions)
    }

    @Test
    @Config(qualifiers = "large-land")
    fun setNoteSelectedForUnknownNoteDefersUntilNextListUpdate() {
        val (_, fragment) = launchFragment()
        deliverNotes(fragment, notes("key-a", "key-b"))

        fragment.setNoteSelected("key-z")
        idle()
        assertEquals(
            listOf(false, false),
            fragment.mNotesAdapter.currentList.map { fragment.mNotesAdapter.isKeyActivated(it.item.simperiumKey) },
        )

        deliverNotes(fragment, notes("key-a", "key-z"))
        idle()
        assertEquals(
            listOf(false, true),
            fragment.mNotesAdapter.currentList.map { fragment.mNotesAdapter.isKeyActivated(it.item.simperiumKey) },
        )
        assertEquals(listOf(1), fragment.selectedNotesPositions)
    }

    @Test
    @Config(qualifiers = "large-land")
    fun trashActionSelectsFollowingNoteUsingActivatedNote() {
        val (activity, fragment) = launchFragment()
        deliverNotes(fragment, notes("key-a", "key-b", "key-c"))
        fragment.setActivatedPosition(0)
        idle()

        fragment.updateSelectionAfterTrashAction()

        assertEquals(1, activity.selectedNotes.size)
        val event = activity.selectedNotes.single()
        assertEquals("key-b", event.noteId)
        assertNull(event.matchOffsets)
        assertFalse(event.isMarkdownEnabled)
        assertFalse(event.isPreviewEnabled)
    }

    @Test
    @Config(qualifiers = "large-land")
    fun trashActionWithExplicitIdsSelectsPrecedingNote() {
        val (activity, fragment) = launchFragment()
        deliverNotes(fragment, notes("key-a", "key-b", "key-c"))

        fragment.updateSelectionAfterTrashAction(listOf("key-c"))

        assertEquals("key-b", activity.selectedNotes.single().noteId)
    }

    @Test
    @Config(qualifiers = "large-land")
    fun trashActionWithoutSelectionOrActivationIsNoOp() {
        val (activity, fragment) = launchFragment()
        deliverNotes(fragment, notes("key-a"))

        fragment.updateSelectionAfterTrashAction()

        assertTrue(activity.selectedNotes.isEmpty())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun setNoteSelectedWithNullIdIsSilentNoOp() {
        val (_, fragment) = launchFragment()
        deliverNotes(fragment, notes("key-a", "key-b"))

        fragment.setNoteSelected(null)
        idle()
        assertEquals(
            listOf(false, false),
            fragment.mNotesAdapter.currentList.map { fragment.mNotesAdapter.isKeyActivated(it.item.simperiumKey) },
        )
        assertTrue(fragment.selectedNotesPositions.isEmpty())
    }

    @Test
    fun scrollToNoteWithNullIdIsSilentNoOp() {
        val (_, fragment) = launchFragment()
        deliverNotes(fragment, notes("key-a", "key-b"))

        fragment.scrollToNote(null)
        idle()
    }

    private fun launchFragment(): Pair<TestHostActivity, NoteListFragment> {
        val controller = Robolectric.buildActivity(TestHostActivity::class.java).setup()
        activityControllers += controller
        val activity = controller.get()
        val fragment = NoteListFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        idle()
        return activity to fragment
    }

    private fun notes(vararg keys: String): List<NoteListItem> =
        keys.map { NoteListItem(simperiumKey = it, title = it.uppercase(), contentPreview = "") }

    private fun deliverNotes(fragment: NoteListFragment, items: List<NoteListItem>) {
        postNoteListUpdate(fragment, NoteListUpdate(items, null, false))
        idle()
    }

    private fun <T : View> emptyViewChild(fragment: NoteListFragment, id: Int): T =
        fragment.requireView().findViewById<View>(android.R.id.empty).findViewById(id)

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

    class TestHostActivity :
        AppCompatActivity(),
        GeneratedComponentManagerHolder,
        NoteListFragment.Callbacks {

        private val componentManager by lazy { ActivityComponentManager(this) }
        val selectedNotes = mutableListOf<NoteSelectionEvent>()

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Simplestyle)
            super.onCreate(savedInstanceState)
        }

        override fun componentManager(): GeneratedComponentManager<*> = componentManager

        override fun generatedComponent(): Any = componentManager.generatedComponent()

        override fun onActionModeCreated() {}

        override fun onActionModeDestroyed() {}

        override fun onNoteSelected(
            noteID: String,
            matchOffsets: String?,
            isMarkdownEnabled: Boolean,
            isPreviewEnabled: Boolean,
        ) {
            selectedNotes.add(NoteSelectionEvent(noteID, matchOffsets, isMarkdownEnabled, isPreviewEnabled))
        }
    }
}
