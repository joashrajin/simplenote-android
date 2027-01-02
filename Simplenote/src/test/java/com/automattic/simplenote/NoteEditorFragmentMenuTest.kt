package com.automattic.simplenote

import android.content.ComponentName
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.core.view.MenuItemCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.widgets.SimplenoteEditText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Characterization tests for the options menu contributed by [NoteEditorFragment].
 *
 * These assert menu inflation, active/trashed note preparation, item dispatch, page menu
 * visibility, and the large-screen landscape guard when hosted inside [NotesActivity].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorFragmentMenuTest {

    private val repository = FakeNotesRepository()
    private var controller: ActivityController<HiltTestActivity>? = null
    private var notesController: ActivityController<NotesActivity>? = null

    @Before
    fun setUp() {
        val application: Simplenote = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
    }

    @After
    fun tearDown() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        runCatching { notesController?.pause()?.stop()?.destroy() }
    }

    @Test
    fun `active note inflates and configures menu item state`() {
        val note = Note("note1").apply {
            content = "hello"
            tags = emptyList()
            isPinned = true
            isPublished = false
            isMarkdownEnabled = false
        }
        repository.notes["note1"] = note

        val (activity, containerId) = setupHost()
        val fragment = addFragment(activity, containerId, "note1")

        val menu = menuOf(activity)
        assertEquals("All note_editor items should be inflated", 15, menu.size())

        val undo = item(activity, R.id.menu_undo)!!
        val redo = item(activity, R.id.menu_redo)!!
        assertEquals("Undo sits first in the toolbar", R.id.menu_undo, menu.getItem(0).itemId)
        assertEquals("Redo sits second in the toolbar", R.id.menu_redo, menu.getItem(1).itemId)
        assertEquals("Checklist follows undo and redo", R.id.menu_checklist, menu.getItem(2).itemId)
        assertEquals("Info follows checklist", R.id.menu_info, menu.getItem(3).itemId)
        assertEquals(activity.getString(R.string.undo), MenuItemCompat.getContentDescription(undo)?.toString())
        assertEquals(activity.getString(R.string.redo), MenuItemCompat.getContentDescription(redo)?.toString())
        assertFalse("Undo starts disabled with no history", undo.isEnabled)
        assertFalse("Redo starts disabled with no history", redo.isEnabled)
        assertNotNull("Undo has an icon", undo.icon)
        assertNotNull("Redo has an icon", redo.icon)
        attachObservableUndoRedoIcons(fragment, activity)
        assertEquals("Undo starts at 30% opacity", expectedDimmedAlpha(), undo.icon!!.alpha)
        assertEquals("Redo starts at 30% opacity", expectedDimmedAlpha(), redo.icon!!.alpha)

        assertTrue("Info action is visible once a note is loaded", item(activity, R.id.menu_info)!!.isVisible)
        assertTrue("Find in note is enabled for an active note", item(activity, R.id.menu_find_in_note)!!.isEnabled)

        val trash = item(activity, R.id.menu_trash)!!
        assertEquals("Trash", activity.getString(R.string.trash), trash.title?.toString())
        assertFalse("Delete is hidden for a note that is not in Trash", item(activity, R.id.menu_delete)!!.isVisible)

        assertTrue("Pin check state reflects the note", item(activity, R.id.menu_pin)!!.isChecked)
        assertFalse("Publish check state reflects the note", item(activity, R.id.menu_publish)!!.isChecked)
        assertFalse("Markdown check state reflects the note", item(activity, R.id.menu_markdown)!!.isChecked)

        assertTrue("Pin is enabled for an active note", item(activity, R.id.menu_pin)!!.isEnabled)
        assertTrue("Share is enabled for an active note", item(activity, R.id.menu_share)!!.isEnabled)
        assertTrue("History is enabled for an active note", item(activity, R.id.menu_history)!!.isEnabled)
        assertTrue("Publish is enabled for an active note", item(activity, R.id.menu_publish)!!.isEnabled)
        assertFalse("Copy Link is disabled when unpublished", item(activity, R.id.menu_copy)!!.isEnabled)
        assertTrue("Markdown is enabled for an active note", item(activity, R.id.menu_markdown)!!.isEnabled)
        assertTrue("Checklist is enabled for an active note", item(activity, R.id.menu_checklist)!!.isEnabled)
        assertTrue("Copy Internal Link is enabled", item(activity, R.id.menu_copy_internal)!!.isEnabled)
        assertTrue("Collaborators is enabled", item(activity, R.id.menu_collaborators)!!.isEnabled)

        note.isMarkdownEnabled = true
        activity.invalidateOptionsMenu()
        idle()
        assertTrue("Markdown check state updates when enabled on note", item(activity, R.id.menu_markdown)!!.isChecked)
    }

    @Test
    fun `published active note enables copy link action`() {
        val note = Note("note1").apply {
            content = "hello"
            tags = emptyList()
            isPublished = true
            setProperty(Note.PUBLISH_URL_PROPERTY, "https://simp.ly/p/test")
        }
        repository.notes["note1"] = note

        val (activity, containerId) = setupHost()
        addFragment(activity, containerId, "note1")

        assertTrue("Publish check state reflects published note", item(activity, R.id.menu_publish)!!.isChecked)
        assertTrue("Copy Link is enabled for a published note", item(activity, R.id.menu_copy)!!.isEnabled)
    }

    @Test
    fun `deleted note disables editing actions and shows restore and delete`() {
        val note = Note("note1").apply {
            content = "hello"
            tags = emptyList()
            isDeleted = true
            isPublished = true
            setProperty(Note.PUBLISH_URL_PROPERTY, "https://simp.ly/p/test")
        }
        repository.notes["note1"] = note

        val (activity, containerId) = setupHost()
        val fragment = addFragment(activity, containerId, "note1")

        assertEquals(
            "Restore",
            activity.getString(R.string.restore),
            item(activity, R.id.menu_trash)!!.title?.toString()
        )
        assertTrue("Delete is shown for a note in Trash", item(activity, R.id.menu_delete)!!.isVisible)
        assertTrue("Info action is visible for a trashed note", item(activity, R.id.menu_info)!!.isVisible)

        assertFalse("Pin is disabled for a trashed note", item(activity, R.id.menu_pin)!!.isEnabled)
        assertFalse("Share is disabled for a trashed note", item(activity, R.id.menu_share)!!.isEnabled)
        assertFalse("History is disabled for a trashed note", item(activity, R.id.menu_history)!!.isEnabled)
        assertFalse("Publish is disabled for a trashed note", item(activity, R.id.menu_publish)!!.isEnabled)
        assertFalse("Copy Link is disabled for a trashed note", item(activity, R.id.menu_copy)!!.isEnabled)
        assertFalse("Markdown is disabled for a trashed note", item(activity, R.id.menu_markdown)!!.isEnabled)
        assertFalse("Checklist is disabled for a trashed note", item(activity, R.id.menu_checklist)!!.isEnabled)
        assertFalse("Undo is disabled for a trashed note", item(activity, R.id.menu_undo)!!.isEnabled)
        assertFalse("Redo is disabled for a trashed note", item(activity, R.id.menu_redo)!!.isEnabled)
        attachObservableUndoRedoIcons(fragment, activity)
        assertEquals("Undo is dimmed in Trash", expectedDimmedAlpha(), item(activity, R.id.menu_undo)!!.icon!!.alpha)
        assertEquals("Redo is dimmed in Trash", expectedDimmedAlpha(), item(activity, R.id.menu_redo)!!.icon!!.alpha)
    }

    @Test
    fun `toolbar undo and redo update states and preserve checklists`() {
        val note = Note("note1").apply {
            content = "- [ ] milk\n- [x] eggs"
            tags = emptyList()
        }
        repository.notes["note1"] = note

        val (activity, containerId) = setupHost()
        val fragment = addFragment(activity, containerId, "note1")

        val editText = activity.findViewById<SimplenoteEditText>(R.id.note_content)
        attachObservableUndoRedoIcons(fragment, activity)
        assertFalse(item(activity, R.id.menu_undo)!!.isEnabled)
        assertFalse(item(activity, R.id.menu_redo)!!.isEnabled)

        editText.setSelection(editText.length())
        editText.onCreateInputConnection(EditorInfo())!!.commitText("\n", 1)
        idle()

        assertEquals("- [ ] milk\n- [x] eggs\n- [ ] ", editText.plainTextContent)
        assertTrue("Undo enables after typing", item(activity, R.id.menu_undo)!!.isEnabled)
        attachObservableUndoRedoIcons(fragment, activity)
        assertEquals(255, item(activity, R.id.menu_undo)!!.icon!!.alpha)
        assertFalse("Redo stays disabled after typing", item(activity, R.id.menu_redo)!!.isEnabled)
        assertEquals(expectedDimmedAlpha(), item(activity, R.id.menu_redo)!!.icon!!.alpha)

        assertTrue(activity.onMenuItemSelected(0, item(activity, R.id.menu_undo)!!))
        idle()

        assertEquals("- [ ] milk\n- [x] eggs", editText.plainTextContent)
        assertFalse("Undo disables once history is exhausted", item(activity, R.id.menu_undo)!!.isEnabled)
        assertTrue("Redo enables after undo", item(activity, R.id.menu_redo)!!.isEnabled)
        attachObservableUndoRedoIcons(fragment, activity)
        assertEquals(255, item(activity, R.id.menu_redo)!!.icon!!.alpha)
        assertEquals(expectedDimmedAlpha(), item(activity, R.id.menu_undo)!!.icon!!.alpha)

        assertTrue(activity.onMenuItemSelected(0, item(activity, R.id.menu_redo)!!))
        idle()

        assertEquals("- [ ] milk\n- [x] eggs\n- [ ] ", editText.plainTextContent)
        assertTrue("Undo re-enables after redo", item(activity, R.id.menu_undo)!!.isEnabled)
        assertFalse("Redo disables after redoing last step", item(activity, R.id.menu_redo)!!.isEnabled)
    }

    @Test
    fun `narrow toolbar hides undo and redo when sync status chip is visible and history is empty`() {
        val note = Note("note1").apply {
            content = "hello"
            tags = emptyList()
        }
        repository.notes["note1"] = note

        val (activity, containerId) = setupHost()
        val fragment = addFragment(activity, containerId, "note1")
        val menu = menuOf(activity)

        fragment.prepareEditorMenu(menu, isPreviewMode = false, context = activity, isSyncStatusChipVisible = true)
        assertFalse("Undo is hidden on narrow screens while sync chip is visible with no history", item(activity, R.id.menu_undo)!!.isVisible)
        assertFalse("Redo is hidden on narrow screens while sync chip is visible with no history", item(activity, R.id.menu_redo)!!.isVisible)

        val editText = activity.findViewById<SimplenoteEditText>(R.id.note_content)
        editText.setSelection(editText.length())
        editText.onCreateInputConnection(EditorInfo())!!.commitText("!", 1)
        idle()

        item(activity, R.id.menu_undo)!!.isVisible = true
        item(activity, R.id.menu_redo)!!.isVisible = true
        fragment.prepareEditorMenu(menu, isPreviewMode = false, context = activity, isSyncStatusChipVisible = true)
        assertTrue("Undo is visible once edits exist", item(activity, R.id.menu_undo)!!.isVisible)
        assertTrue("Undo is enabled once edits exist", item(activity, R.id.menu_undo)!!.isEnabled)
        assertTrue("Redo is visible once edits exist", item(activity, R.id.menu_redo)!!.isVisible)
    }

    @Test
    fun `selecting collaborators launches the collaborators screen`() {
        val note = Note("note1").apply {
            content = "hello"
            tags = emptyList()
        }
        repository.notes["note1"] = note

        val (activity, containerId) = setupHost()
        addFragment(activity, containerId, "note1")

        val collaboratorsItem = item(activity, R.id.menu_collaborators)
        assertNotNull(collaboratorsItem)

        val handled = activity.onMenuItemSelected(0, collaboratorsItem!!)
        assertTrue("Fragment should handle the collaborators menu item", handled)

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("Selecting collaborators should start an activity", started)
        assertEquals(
            ComponentName(activity, CollaboratorsActivity::class.java),
            started?.component
        )
        assertEquals("note1", started?.getStringExtra(CollaboratorsActivity.NOTE_ID_ARG))
    }

    @Test
    fun `selecting an unhandled menu item returns false`() {
        val note = Note("note1").apply {
            content = "hello"
            tags = emptyList()
        }
        repository.notes["note1"] = note

        val (activity, containerId) = setupHost()
        addFragment(activity, containerId, "note1")

        val unhandledItem = menuOf(activity).add(Menu.NONE, View.generateViewId(), Menu.NONE, "Other")
        assertFalse(
            "Unhandled menu items should return false for the host activity",
            activity.onMenuItemSelected(0, unhandledItem)
        )
    }

    @Test
    fun `coming back shows a change made meanwhile to a note with no synced copy at all`() {
        repository.notes["note1"] = Note("note1").apply {
            content = "hello"
            tags = emptyList()
        }
        val (activity, containerId) = setupHost()
        addFragment(activity, containerId, "note1")
        controller!!.pause()
        idle()
        repository.notes["note1"] = Note("note1").apply {
            content = "changed elsewhere"
            tags = emptyList()
        }

        controller!!.resume()
        idle()

        val editText = activity.findViewById<SimplenoteEditText>(R.id.note_content)
        assertEquals("changed elsewhere", editText.plainTextContent)
    }

    @Test
    fun `menu stays while the activity is paused`() {
        repository.notes["note1"] = Note("note1").apply {
            content = "hello"
            tags = emptyList()
        }
        val (activity, containerId) = setupHost()
        addFragment(activity, containerId, "note1")

        controller!!.pause()
        idle()

        assertNotNull("The toolbar behind a chooser keeps the editor items", item(activity, R.id.menu_info))
    }

    @Test
    fun `menu leaves when the pager hides the page menu`() {
        repository.notes["note1"] = Note("note1").apply {
            content = "hello"
            tags = emptyList()
        }
        val (activity, containerId) = setupHost()
        val fragment = addFragment(activity, containerId, "note1")

        fragment.setMenuVisibility(false)
        idle()

        assertEquals("No editor item stays on another page", 0, menuOf(activity).size())
        assertFalse(
            "A hidden page does not act on menu selections",
            activity.onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, menuItemFor(activity, R.id.menu_collaborators))
        )
        assertNull(shadowOf(activity).nextStartedActivity)

        fragment.setMenuVisibility(true)
        idle()

        assertNotNull("The items return with the page", item(activity, R.id.menu_info))
    }

    @Test
    @Config(sdk = [35], qualifiers = "large-land")
    fun `large screen landscape NotesActivity does not duplicate editor menu items`() {
        val application: Simplenote = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()

        val opened = Robolectric.buildActivity(NotesActivity::class.java).setup()
        notesController = opened
        idle()

        val activity = opened.get()
        val editorFragment = activity.supportFragmentManager.fragments
            .filterIsInstance<NoteEditorFragment>()
            .single()
        assertTrue("NoteEditorFragment should be resumed in NotesActivity", editorFragment.isResumed)

        val menu = activity.findViewById<Toolbar>(R.id.toolbar).menu
        val undoCount = (0 until menu.size()).count { menu.getItem(it).itemId == R.id.menu_undo }
        val redoCount = (0 until menu.size()).count { menu.getItem(it).itemId == R.id.menu_redo }
        val checklistCount = (0 until menu.size()).count { menu.getItem(it).itemId == R.id.menu_checklist }
        val infoCount = (0 until menu.size()).count { menu.getItem(it).itemId == R.id.menu_info }
        assertEquals("NotesActivity should have a single undo item", 1, undoCount)
        assertEquals("NotesActivity should have a single redo item", 1, redoCount)
        assertEquals("NotesActivity should have a single checklist item", 1, checklistCount)
        assertEquals("NotesActivity should have a single info item", 1, infoCount)
        assertFalse("Undo is hidden when no note is selected", menu.findItem(R.id.menu_undo)!!.isVisible)
        assertFalse("Redo is hidden when no note is selected", menu.findItem(R.id.menu_redo)!!.isVisible)
    }

    private fun setupHost(): Pair<HiltTestActivity, Int> {
        val opened = Robolectric.buildActivity(HiltTestActivity::class.java).setup()
        controller = opened
        val activity = opened.get()
        val toolbar = Toolbar(activity).apply { id = R.id.toolbar }
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(toolbar)
                addView(container)
            }
        )
        activity.setSupportActionBar(toolbar)
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentAttached(
                    fm: FragmentManager,
                    f: Fragment,
                    context: Context
                ) {
                    if (f is NoteEditorFragment) {
                        f.notesRepository = repository
                    }
                }
            },
            false
        )
        return activity to container.id
    }

    private fun addFragment(
        activity: AppCompatActivity,
        containerId: Int,
        key: String
    ): NoteEditorFragment {
        val fragment = NoteEditorFragment().apply {
            arguments = Bundle().apply { putString(NoteEditorFragment.ARG_ITEM_ID, key) }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(containerId, fragment, "editor_fragment")
            .commitNow()
        idle()
        return fragment
    }

    private fun menuOf(activity: AppCompatActivity): Menu =
        activity.findViewById<Toolbar>(R.id.toolbar).menu

    private fun item(activity: AppCompatActivity, id: Int): MenuItem? = menuOf(activity).findItem(id)

    private fun expectedDimmedAlpha(): Int =
        ColorDrawable(Color.BLACK).apply { alpha = (0.3 * 255).toInt() }.alpha

    private fun attachObservableUndoRedoIcons(fragment: NoteEditorFragment, activity: AppCompatActivity) {
        // VectorDrawable.getAlpha() returns 0 under Robolectric; attach ColorDrawables
        // before prepareEditorMenu so DrawableUtils.setMenuItemAlpha() is directly observable.
        val menu = menuOf(activity)
        menu.findItem(R.id.menu_undo)!!.icon = ColorDrawable(Color.BLACK)
        menu.findItem(R.id.menu_redo)!!.icon = ColorDrawable(Color.BLACK)
        fragment.prepareEditorMenu(menu, isPreviewMode = false, context = activity)
    }

    private fun menuItemFor(activity: AppCompatActivity, id: Int): MenuItem =
        PopupMenu(activity, activity.window.decorView).menu.add(Menu.NONE, id, Menu.NONE, "")

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    private class FakeNotesRepository : NotesRepository {
        val changes = MutableSharedFlow<NoteChange>()
        val notes = mutableMapOf<String, Note>()

        override suspend fun getNote(key: String): Note? = notes[key]
        override suspend fun setPinned(keys: List<String>, pinned: Boolean) = emptyList<Note>()
        override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? = null
        override suspend fun setPublished(key: String, published: Boolean): Note? = null
        override suspend fun setTrashed(keys: List<String>, trashed: Boolean) = emptyList<Note>()
        override suspend fun permanentlyDelete(key: String) {}
        override suspend fun getRevisions(key: String, max: Int): RevisionsResult = RevisionsResult.Failure
        override suspend fun referencesTo(key: String): List<NoteReference> = emptyList()
        override suspend fun interlinkSuggestions(
            titleFilter: String,
            sort: SortOrder,
            excludeNoteKey: String?,
        ): NoteQueryResult =
            NoteQueryResult.InvalidQuery
        override fun noteChanges(): Flow<NoteChange> = changes
        override suspend fun search(request: NoteSearchRequest): NoteQueryResult = error("unused")
        override suspend fun createNote(content: String, key: String?): Note = error("unused")
        override suspend fun saveNote(note: Note) = error("unused")
        override suspend fun emptyTrash() = error("unused")
        override suspend fun trashedNoteCount(): Int = error("unused")
        override suspend fun hasUnsyncedNotes(): Boolean = error("unused")
        override suspend fun allNotesForExport(): List<Note> = error("unused")
        override fun noteForImport(content: String): Note = error("unused")
        override fun noteForImport(exportedJson: JSONObject): Note = error("unused")
        override fun saveImportedNote(note: Note) = error("unused")
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
