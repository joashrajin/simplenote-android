package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Looper
import android.view.Menu
import android.view.View
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.BrowserUtils
import com.google.android.material.tabs.TabLayout
import dagger.hilt.android.internal.managers.ActivityComponentManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.internal.GeneratedComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers

/**
 * Tests for the unified editor/preview options menu owned by [NoteEditorActivity] and prepared by
 * [NoteEditorFragment], verifying that [NoteMarkdownFragment] no longer contributes a duplicate
 * menu and that normal, published, trashed, and loading notes behave consistently across Edit,
 * Preview, and large-screen landscape preview modes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteMarkdownFragmentMenuTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val repository = FakeNotesRepository()

    @Before
    fun setUp() {
        hiltRule.inject()
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(
            android.content.pm.PackageInfo().apply { packageName = "com.google.android.webview" }
        )
    }

    @Test
    fun `markdown fragment does not contribute a duplicate options menu`() = runTest {
        val note = Note("note1").apply {
            content = "# Heading"
            isMarkdownEnabled = true
        }
        repository.notes["note1"] = note

        val host = setupMarkdownHost()
        val fragment = NoteMarkdownFragment().apply {
            arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, "note1") }
        }
        host.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "markdown_fragment")
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, host.findViewById<Toolbar>(R.id.toolbar).menu.size())
    }

    @Test
    fun `unified activity menu enables note actions and dims only checklist in preview`() {
        val note = Note("note1").apply {
            content = "# Hello"
            isPinned = true
            isPublished = false
            isMarkdownEnabled = true
            isPreviewEnabled = true
        }
        val activity = launchEditorActivity(markdownEnabled = true, previewEnabled = true)
        setEditorNote(activity, note)

        val menu = createAndPrepareMenu(activity)
        assertEquals("All note_editor items should be inflated", 14, menu.size())

        val undo = menu.findItem(R.id.menu_undo)!!
        assertFalse("Undo is disabled in Preview", undo.isEnabled)
        assertEquals("Undo is dimmed to 30% alpha in Preview", expectedDimmedAlpha(), undo.icon!!.alpha)

        val redo = menu.findItem(R.id.menu_redo)!!
        assertFalse("Redo is disabled in Preview", redo.isEnabled)
        assertEquals("Redo is dimmed to 30% alpha in Preview", expectedDimmedAlpha(), redo.icon!!.alpha)

        val info = menu.findItem(R.id.menu_info)!!
        assertTrue("Info is visible in Preview", info.isVisible)
        assertTrue("Info is enabled in Preview", info.isEnabled)
        assertEquals("Info has full opacity in Preview", 255, info.icon!!.alpha)

        val checklist = menu.findItem(R.id.menu_checklist)!!
        assertFalse("Checklist is disabled in Preview", checklist.isEnabled)
        assertEquals("Checklist is dimmed to 30% alpha in Preview", expectedDimmedAlpha(), checklist.icon!!.alpha)

        assertTrue("Pin is enabled in Preview", menu.findItem(R.id.menu_pin)!!.isEnabled)
        assertTrue("Pin check state reflects note", menu.findItem(R.id.menu_pin)!!.isChecked)
        assertTrue("Share is enabled in Preview", menu.findItem(R.id.menu_share)!!.isEnabled)
        assertTrue("History is enabled in Preview", menu.findItem(R.id.menu_history)!!.isEnabled)
        assertTrue("Publish is enabled in Preview", menu.findItem(R.id.menu_publish)!!.isEnabled)
        assertFalse("Publish check state reflects note", menu.findItem(R.id.menu_publish)!!.isChecked)
        assertFalse("Copy Link is disabled when unpublished", menu.findItem(R.id.menu_copy)!!.isEnabled)
        assertTrue("Markdown toggle is enabled in Preview", menu.findItem(R.id.menu_markdown)!!.isEnabled)
        assertTrue("Markdown check state reflects note", menu.findItem(R.id.menu_markdown)!!.isChecked)
        assertTrue("Copy Internal Link is enabled", menu.findItem(R.id.menu_copy_internal)!!.isEnabled)
        assertTrue("Collaborators is enabled", menu.findItem(R.id.menu_collaborators)!!.isEnabled)
        assertTrue("Trash is enabled", menu.findItem(R.id.menu_trash)!!.isEnabled)
        assertEquals(activity.getString(R.string.trash), menu.findItem(R.id.menu_trash)!!.title?.toString())
        assertFalse("Delete is hidden for non-trashed note", menu.findItem(R.id.menu_delete)!!.isVisible)
    }

    @Test
    fun `unified activity menu enables copy link for published note in preview and checklist in edit`() {
        val note = Note("note1").apply {
            content = "# Published"
            isPublished = true
            setProperty(Note.PUBLISH_URL_PROPERTY, "http://simp.ly/p/note1")
            isMarkdownEnabled = true
            isPreviewEnabled = true
        }
        val activity = launchEditorActivity(markdownEnabled = true, previewEnabled = true)
        setEditorNote(activity, note)

        val previewMenu = createAndPrepareMenu(activity)
        assertTrue("Publish is checked", previewMenu.findItem(R.id.menu_publish)!!.isChecked)
        assertTrue("Copy Link is enabled for published note in Preview", previewMenu.findItem(R.id.menu_copy)!!.isEnabled)
        assertFalse("Checklist is disabled in Preview", previewMenu.findItem(R.id.menu_checklist)!!.isEnabled)

        // Switch to Edit tab and verify Checklist becomes enabled at full opacity.
        activity.findViewById<ViewPager2>(R.id.pager).setCurrentItem(0, false)
        val editMenu = createAndPrepareMenu(activity)
        val checklist = editMenu.findItem(R.id.menu_checklist)!!
        assertTrue("Checklist is enabled in Edit", checklist.isEnabled)
        assertEquals("Checklist has full opacity in Edit", 255, checklist.icon!!.alpha)
        assertTrue("Copy Link remains enabled in Edit", editMenu.findItem(R.id.menu_copy)!!.isEnabled)
    }

    @Test
    fun `unified activity menu preserves trash restrictions across edit and preview`() {
        val note = Note("note1").apply {
            content = "# Trashed"
            isDeleted = true
            isPublished = true
            setProperty(Note.PUBLISH_URL_PROPERTY, "http://simp.ly/p/note1")
            isMarkdownEnabled = true
            isPreviewEnabled = true
        }
        val activity = launchEditorActivity(markdownEnabled = true, previewEnabled = true)
        setEditorNote(activity, note)

        for (tab in listOf(0, 1)) {
            activity.findViewById<ViewPager2>(R.id.pager).setCurrentItem(tab, false)
            val menu = createAndPrepareMenu(activity)
            assertEquals(activity.getString(R.string.restore), menu.findItem(R.id.menu_trash)!!.title?.toString())
            assertTrue("Delete is visible for trashed note", menu.findItem(R.id.menu_delete)!!.isVisible)
            assertFalse("Pin is disabled in Trash", menu.findItem(R.id.menu_pin)!!.isEnabled)
            assertFalse("Share is disabled in Trash", menu.findItem(R.id.menu_share)!!.isEnabled)
            assertFalse("History is disabled in Trash", menu.findItem(R.id.menu_history)!!.isEnabled)
            assertFalse("Publish is disabled in Trash", menu.findItem(R.id.menu_publish)!!.isEnabled)
            assertFalse("Copy Link is disabled in Trash", menu.findItem(R.id.menu_copy)!!.isEnabled)
            assertFalse("Markdown is disabled in Trash", menu.findItem(R.id.menu_markdown)!!.isEnabled)
            assertFalse("Checklist is disabled in Trash", menu.findItem(R.id.menu_checklist)!!.isEnabled)
            assertFalse("Undo is disabled in Trash", menu.findItem(R.id.menu_undo)!!.isEnabled)
            assertFalse("Redo is disabled in Trash", menu.findItem(R.id.menu_redo)!!.isEnabled)
        }
    }

    @Test
    fun `unified activity menu disables trash and hides delete while note is loading`() {
        val activity = launchEditorActivity(markdownEnabled = true, previewEnabled = true)

        val menu = createAndPrepareMenu(activity)
        assertFalse("Trash is disabled before note loads", menu.findItem(R.id.menu_trash)!!.isEnabled)
        assertFalse("Delete is hidden before note loads", menu.findItem(R.id.menu_delete)!!.isVisible)
        assertFalse("Checklist is disabled in Preview while loading", menu.findItem(R.id.menu_checklist)!!.isEnabled)
    }

    @Test
    fun `disabling markdown from preview switches to edit hides tabs and persists preview false`() = runTest {
        val activity = launchEditorActivity(noteId = "note1", markdownEnabled = true, previewEnabled = true)
        ReflectionHelpers.setField(activity, "mNoteEditorStreams", NoteEditorStreams(repository, this))
        val pager = activity.findViewById<ViewPager2>(R.id.pager)
        val tabs = activity.findViewById<TabLayout>(R.id.tabs)
        assertEquals(1, pager.currentItem)
        assertEquals(View.VISIBLE, tabs.visibility)

        activity.setMarkdownEnabled(false)
        runCurrent()

        assertEquals(0, pager.currentItem)
        assertEquals(View.GONE, tabs.visibility)
        assertFalse(pager.isUserInputEnabled)
        assertFalse(ReflectionHelpers.getField<Boolean>(activity, "isPreviewEnabled"))
        assertEquals(listOf("note1" to false), repository.previewUpdates)
    }

    @Test
    fun `large screen landscape markdown preview disables only checklist for non-trashed note`() {
        val activity = launchEditorActivity(markdownEnabled = true, previewEnabled = false)
        val editorFragment = editorFragment(activity)
        val note = Note("note1").apply {
            content = "# Tablet"
            isPublished = true
            setProperty(Note.PUBLISH_URL_PROPERTY, "http://simp.ly/p/note1")
            isMarkdownEnabled = true
        }
        ReflectionHelpers.setField(editorFragment, "mNote", note)
        val webView = WebView(activity).apply { visibility = View.VISIBLE }
        ReflectionHelpers.setField(editorFragment, "mMarkdown", webView)

        val menu = createAndPrepareMenu(activity)
        assertTrue(menu.findItem(R.id.menu_info)!!.isEnabled)
        assertTrue(menu.findItem(R.id.menu_pin)!!.isEnabled)
        assertTrue(menu.findItem(R.id.menu_share)!!.isEnabled)
        assertTrue(menu.findItem(R.id.menu_history)!!.isEnabled)
        assertTrue(menu.findItem(R.id.menu_publish)!!.isEnabled)
        assertTrue(menu.findItem(R.id.menu_copy)!!.isEnabled)
        assertTrue(menu.findItem(R.id.menu_markdown)!!.isEnabled)
        assertFalse(menu.findItem(R.id.menu_checklist)!!.isEnabled)
        assertEquals(expectedDimmedAlpha(), menu.findItem(R.id.menu_checklist)!!.icon!!.alpha)
    }

    @Test
    fun `showInfo does not crash when information menu item is null`() {
        val activity = launchEditorActivity(markdownEnabled = true, previewEnabled = true)
        val editorFragment = editorFragment(activity)
        ReflectionHelpers.setField(editorFragment, "mInformationMenuItem", null)

        editorFragment.showInfo()
        assertNotNull(editorFragment)
    }

    @Test
    fun `snackbar anchor resolves to root note_editor_root container`() {
        val activity = launchEditorActivity(markdownEnabled = true, previewEnabled = true)
        val editorFragment = editorFragment(activity)

        assertEquals(
            activity.findViewById<View>(R.id.note_editor_root),
            editorFragment.snackbarAnchorView(activity)
        )
    }

    private fun expectedDimmedAlpha(): Int =
        ColorDrawable(Color.BLACK).apply { alpha = (0.3 * 255).toInt() }.alpha

    private fun launchEditorActivity(
        noteId: String? = null,
        markdownEnabled: Boolean = false,
        previewEnabled: Boolean = false,
    ): NoteEditorActivity {
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java).apply {
            noteId?.let { putExtra(NoteEditorFragment.ARG_ITEM_ID, it) }
            putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, markdownEnabled)
            putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, previewEnabled)
        }
        val activity = Robolectric.buildActivity(NoteEditorActivity::class.java, intent)
            .create()
            .start()
            .visible()
            .get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun editorFragment(activity: NoteEditorActivity): NoteEditorFragment =
        activity.supportFragmentManager.findFragmentByTag("f0") as NoteEditorFragment

    private fun setEditorNote(activity: NoteEditorActivity, note: Note) {
        ReflectionHelpers.setField(activity, "mNote", note)
        ReflectionHelpers.setField(editorFragment(activity), "mNote", note)
    }

    private fun createAndPrepareMenu(activity: NoteEditorActivity): Menu {
        val menu = activity.findViewById<Toolbar>(R.id.toolbar).menu
        menu.clear()
        activity.onCreateOptionsMenu(menu)
        // AnimatedVectorDrawable.getAlpha() returns 0 under Robolectric; attach ColorDrawables
        // before onPrepareOptionsMenu so DrawableUtils.setMenuItemAlpha() is directly observable.
        assertNotNull(menu.findItem(R.id.menu_undo)!!.icon)
        assertNotNull(menu.findItem(R.id.menu_redo)!!.icon)
        assertNotNull(menu.findItem(R.id.menu_info)!!.icon)
        assertNotNull(menu.findItem(R.id.menu_checklist)!!.icon)
        menu.findItem(R.id.menu_undo)!!.icon = ColorDrawable(Color.BLACK)
        menu.findItem(R.id.menu_redo)!!.icon = ColorDrawable(Color.BLACK)
        menu.findItem(R.id.menu_info)!!.icon = ColorDrawable(Color.BLACK)
        menu.findItem(R.id.menu_checklist)!!.icon = ColorDrawable(Color.BLACK)
        activity.onPrepareOptionsMenu(menu)
        return menu
    }

    private fun setupMarkdownHost(): AppCompatActivity {
        val activity = Robolectric.buildActivity(MenuHostActivity::class.java).setup().get()
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentAttached(
                    fm: androidx.fragment.app.FragmentManager,
                    f: androidx.fragment.app.Fragment,
                    context: Context
                ) {
                    if (f is NoteMarkdownFragment) {
                        f.notesRepository = repository
                    }
                }
            },
            false
        )
        return activity
    }

    class MenuHostActivity : AppCompatActivity(), GeneratedComponentManagerHolder {
        private val componentManager by lazy { ActivityComponentManager(this) }

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Simplestyle)
            super.onCreate(savedInstanceState)
            val toolbar = Toolbar(this)
            toolbar.id = R.id.toolbar
            setContentView(toolbar)
            setSupportActionBar(toolbar)
        }

        override fun componentManager(): GeneratedComponentManager<*> = componentManager
        override fun generatedComponent(): Any = componentManager.generatedComponent()
    }

    private class FakeNotesRepository : NotesRepository {
        val changes = MutableSharedFlow<NoteChange>()
        val notes = mutableMapOf<String, Note>()
        val previewUpdates = mutableListOf<Pair<String, Boolean>>()

        override suspend fun getNote(key: String): Note? = notes[key]
        override suspend fun setPinned(keys: List<String>, pinned: Boolean) = emptyList<Note>()
        override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? {
            previewUpdates.add(key to enabled)
            return notes[key]?.apply { isPreviewEnabled = enabled }
        }
        override suspend fun setPublished(key: String, published: Boolean): Note? = null
        override suspend fun setTrashed(keys: List<String>, trashed: Boolean) = emptyList<Note>()
        override suspend fun permanentlyDelete(key: String) {}
        override suspend fun getRevisions(key: String, max: Int): RevisionsResult = RevisionsResult.Failure
        override suspend fun referencesTo(key: String): List<NoteReference> = emptyList()
        override suspend fun interlinkSuggestions(titleFilter: String, sort: SortOrder): NoteQueryResult =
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
}
