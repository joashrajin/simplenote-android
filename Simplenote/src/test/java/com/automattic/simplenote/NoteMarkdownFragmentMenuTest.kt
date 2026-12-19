package com.automattic.simplenote

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.Lifecycle
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.BrowserUtils
import dagger.hilt.android.internal.managers.ActivityComponentManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.internal.GeneratedComponentManager
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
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
import org.robolectric.shadows.ShadowWebView

/**
 * Characterization tests for the options menu contributed by [NoteMarkdownFragment].
 *
 * These assert the observable menu state (visibility, enabled, checked, titles) and that
 * menu item selection is dispatched to the fragment. They are the regression safety net for
 * migrating the fragment from the deprecated options-menu callbacks to a MenuProvider.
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
    fun `loaded note configures menu item state`() = runTest {
        val note = Note("note1").apply {
            content = "hello"
            isPinned = true
            isPublished = false
            isMarkdownEnabled = true
        }
        repository.notes["note1"] = note

        val activity = setupHost()
        addFragment(activity, "note1")

        val menu = menuOf(activity)
        assertEquals("All note_markdown items should be inflated", 12, menu.size())

        assertTrue("Info action is visible once a note is loaded", item(activity, R.id.menu_info)!!.isVisible)

        val trash = item(activity, R.id.menu_trash)!!
        assertEquals("Trash", activity.getString(R.string.trash), trash.title?.toString())
        assertTrue("Trash is enabled once the note is loaded", trash.isEnabled)

        assertFalse("Delete is hidden for a note that is not in Trash", item(activity, R.id.menu_delete)!!.isVisible)

        assertTrue("Pin check state reflects the note", item(activity, R.id.menu_pin)!!.isChecked)
        assertFalse("Publish check state reflects the note", item(activity, R.id.menu_publish)!!.isChecked)
        assertTrue("Markdown check state reflects the note", item(activity, R.id.menu_markdown)!!.isChecked)

        assertFalse("Pin is not actionable", item(activity, R.id.menu_pin)!!.isEnabled)
        assertFalse("Publish is not actionable", item(activity, R.id.menu_publish)!!.isEnabled)
        assertFalse("Copy Link is not actionable", item(activity, R.id.menu_copy)!!.isEnabled)
        assertFalse("Markdown is not actionable", item(activity, R.id.menu_markdown)!!.isEnabled)
        assertTrue("Copy Internal Link is actionable", item(activity, R.id.menu_copy_internal)!!.isEnabled)
        assertTrue("Collaborators is actionable", item(activity, R.id.menu_collaborators)!!.isEnabled)
    }

    @Test
    fun `deleted note shows restore and delete actions`() = runTest {
        val note = Note("note1").apply {
            content = "hello"
            isDeleted = true
        }
        repository.notes["note1"] = note

        val activity = setupHost()
        addFragment(activity, "note1")

        assertEquals(
            "Restore",
            activity.getString(R.string.restore),
            item(activity, R.id.menu_trash)!!.title?.toString()
        )
        assertTrue("Delete is shown for a note in Trash", item(activity, R.id.menu_delete)!!.isVisible)
        assertTrue("Info action is visible once a note is loaded", item(activity, R.id.menu_info)!!.isVisible)
    }

    @Test
    fun `trash is disabled while the note is still loading`() {
        // Defer the loadNote coroutine so the fragment stays in its loading state.
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            val note = Note("note1").apply { content = "hello" }
            repository.notes["note1"] = note

            val activity = setupHost()
            val fragment = NoteMarkdownFragment().apply {
                arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, "note1") }
            }
            activity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment, "markdown_fragment")
                .commitNow()
            shadowOf(Looper.getMainLooper()).idle()

            val menu = menuOf(activity)
            assertTrue("Menu should be created even before the note loads", menu.size() > 0)
            assertFalse(
                "Trash is disabled until the note finishes loading",
                item(activity, R.id.menu_trash)!!.isEnabled
            )
            assertFalse("Delete is hidden until the note is loaded", item(activity, R.id.menu_delete)!!.isVisible)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `selecting collaborators launches the collaborators screen`() = runTest {
        val note = Note("note1").apply { content = "hello" }
        repository.notes["note1"] = note

        val activity = setupHost()
        addFragment(activity, "note1")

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
    }

    @Test
    fun `menu is only shown while the fragment is resumed`() = runTest {
        val note = Note("note1").apply { content = "hello" }
        repository.notes["note1"] = note

        val activity = setupHost()
        val fragment = NoteMarkdownFragment().apply {
            arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, "note1") }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "markdown_fragment")
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()

        assertNotNull("Markdown menu is shown while the fragment is resumed",
            item(activity, R.id.menu_copy_internal))

        activity.supportFragmentManager.beginTransaction()
            .setMaxLifecycle(fragment, Lifecycle.State.STARTED)
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull("Markdown menu is hidden when the fragment is capped at STARTED",
            item(activity, R.id.menu_copy_internal))

        activity.supportFragmentManager.beginTransaction()
            .setMaxLifecycle(fragment, Lifecycle.State.RESUMED)
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        assertNotNull("Markdown menu is shown again once the fragment resumes",
            item(activity, R.id.menu_copy_internal))
    }

    private fun setupHost(): AppCompatActivity {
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

    private fun TestScope.addFragment(activity: AppCompatActivity, key: String) {
        val fragment = NoteMarkdownFragment().apply {
            arguments = Bundle().apply { putString(NoteMarkdownFragment.ARG_ITEM_ID, key) }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "markdown_fragment")
            .commitNow()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun menuOf(activity: AppCompatActivity): Menu =
        activity.findViewById<Toolbar>(R.id.toolbar).menu

    private fun item(activity: AppCompatActivity, id: Int): MenuItem? = menuOf(activity).findItem(id)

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

        override suspend fun getNote(key: String): Note? = notes[key]
        override suspend fun setPinned(keys: List<String>, pinned: Boolean) = emptyList<Note>()
        override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? = null
        override suspend fun setPublished(key: String, published: Boolean): Note? = null
        override suspend fun setTrashed(keys: List<String>, trashed: Boolean) = emptyList<Note>()
        override suspend fun permanentlyDelete(key: String) {}
        override suspend fun getRevisions(key: String, max: Int): RevisionsResult = RevisionsResult.Failure
        override suspend fun referencesTo(key: String): List<NoteReference> = emptyList()
        override suspend fun interlinkSuggestions(titleFilter: String, sort: SortOrder): NoteQueryResult =
            NoteQueryResult.InvalidQuery
        override fun noteChanges(): Flow<NoteChange> = changes
        override suspend fun search(request: NoteSearchRequest): NoteQueryResult = error("unused")
        override suspend fun createNote(
            content: String,
            key: String?,
            isMarkdownEnabled: Boolean,
            tagString: String?,
        ): Note = error("unused")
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