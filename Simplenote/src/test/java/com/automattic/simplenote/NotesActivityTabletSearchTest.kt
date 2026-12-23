package com.automattic.simplenote

import android.os.Looper
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.appcompat.widget.SearchView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagUtils
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

/**
 * Search on a large screen in landscape, where opening a note rebuilds the menu that holds the search box. The
 * production application runs, as in [NotesActivityTabletResumeSelectionTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletSearchTest {
    private lateinit var controller: ActivityController<NotesActivity>

    @After
    fun closeNotes() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun openingANoteBeforeTypingLeavesTheSearchOpenAndAbleToClose() {
        openNotesWithOneNote()
        searchItem().expandActionView()
        waitUntil("the list is searching") { list().isSearching }

        list().onNoteClick(list().mNotesAdapter.currentList.single().item, 0)
        repeat(10) { idle() }

        assertTrue(searchItem().isActionViewExpanded)

        searchItem().collapseActionView()
        repeat(10) { idle() }

        assertFalse(list().isSearching)
    }

    @Test
    fun openingSearchWithTheListHiddenShowsTheListAndClosingLeavesIt() {
        openNotesWithTheNoteInThePane()
        controller.get().onOptionsItemSelected(menuItem(R.id.menu_sidebar))
        settle()
        assertTrue(list().isHidden)

        searchItem().expandActionView()
        settle()
        assertFalse(list().isHidden)

        searchItem().collapseActionView()
        settle()
        assertFalse(list().isHidden)

        controller.pause().resume()
        settle()
        assertFalse(list().isHidden)
    }

    @Test
    fun aMenuRebuiltDuringASearchLeavesAListTheUserHidHidden() {
        openNotesWithTheNoteInThePane()
        searchItem().expandActionView()
        settle()
        controller.get().onOptionsItemSelected(menuItem(R.id.menu_sidebar))
        settle()
        assertTrue(list().isHidden)

        controller.get().invalidateOptionsMenu()
        settle()

        assertTrue(searchItem().isActionViewExpanded)
        assertTrue(list().isHidden)
    }

    @Test
    fun aHalfTypedTagShowsTheNotesOfTheTagsItBegins() {
        openNotesWithOneNote()
        val application: Simplenote = ApplicationProvider.getApplicationContext()
        for (name in listOf("work", "workshop")) {
            val tag = application.mBuckets.tags.newObject(TagUtils.hashTag(name))
            tag.name = name
            tag.save()
            val note: Note = application.mBuckets.notes.newObject("$name-note")
            note.content = "Tagged $name"
            note.creationDate = Calendar.getInstance()
            note.modificationDate = note.creationDate
            note.setTagString(name)
            note.save()
        }
        waitUntil("the list shows the three notes") { listedKeys().size == 3 }
        searchItem().expandActionView()
        fun search(query: String, submit: Boolean, vararg keys: String) {
            searchView().setQuery(query, submit)
            settle()
            waitUntil("$query shows ${keys.toList()}") { listedKeys().sorted() == keys.sorted() }
        }

        search("tag:wo", false, "work-note", "workshop-note")
        search("tag:", false, "tablet-search-note", "work-note", "workshop-note")
        // A whole name is that tag alone.
        search("tag:work", false, "work-note")
        search("tag:wo", false, "work-note", "workshop-note")
        // As a recent search tapped later is.
        search("tag:wo", true, "work-note", "workshop-note")
    }

    @Test
    fun aSearchBoxOpenedAgainKeepsWhatIsSearchedFor() {
        openNotesWithOneNote()
        // Searching with no box open, as when the menu is rebuilt under a search.
        list().searchNotes("note", true)

        controller.get().invalidateOptionsMenu()
        repeat(10) { idle() }

        assertTrue(searchItem().isActionViewExpanded)
        assertEquals("note", list().searchQuery)
    }

    @Test
    fun aRebuiltMenuKeepsTheTypedSearchInTheBoxAndTheList() {
        openNotesWithTheNoteInThePane()
        searchItem().expandActionView()
        searchView().setQuery("note", false)
        val typed = searchItem()

        controller.get().invalidateOptionsMenu()
        settle()

        assertNotSame(typed, searchItem())
        assertTrue(searchItem().isActionViewExpanded)
        assertEquals("note", searchView().query.toString())
        assertEquals("note", list().searchQuery)
    }

    @Test
    fun aRebuiltMenuDoesNotBringBackWhatWasSearchedWhenTheNoteWasOpened() {
        openNotesWithTheNoteInThePane()
        // Taken before the search, so the test does not depend on what the full-text index finds.
        val row = list().mNotesAdapter.currentList.single().item
        searchItem().expandActionView()
        searchView().setQuery("note", false)
        settle()
        list().onNoteClick(row, 0)
        settle()
        searchView().setQuery("no", false)
        val typed = searchItem()

        controller.get().invalidateOptionsMenu()
        settle()

        assertNotSame(typed, searchItem())
        assertEquals("no", searchView().query.toString())
        assertEquals("no", list().searchQuery)
    }

    @Test
    fun aSearchBoxTheUserEmptiedStaysEmptyInARebuiltMenu() {
        openNotesWithTheNoteInThePane()
        searchItem().expandActionView()
        searchView().setQuery("note", false)
        settle()
        searchView().setQuery("", false)
        settle()
        val emptied = searchItem()

        controller.get().invalidateOptionsMenu()
        settle()

        assertNotSame(emptied, searchItem())
        assertEquals("", searchView().query.toString())
        assertEquals("", list().searchQuery)
    }

    @Test
    fun anAutosaveDuringASearchLeavesTheEditorItsFocusAndKeyboard() {
        openNotesWithTheNoteInThePane()
        searchItem().expandActionView()
        settle()
        val box = searchItem()
        val editor = editor()
        val inputMethodManager = controller.get().getSystemService(InputMethodManager::class.java)
        editor.requestFocus()
        inputMethodManager.showSoftInput(editor, 0)
        assertTrue(editor.isFocused)
        // Stale until the save refreshes the menu.
        menuItem(R.id.menu_pin).isChecked = true

        editor.append(" more")
        waitUntil("the save refreshes the menu") { !menuItem(R.id.menu_pin).isChecked }
        settle()

        assertTrue(editor.isFocused)
        assertTrue(shadowOf(inputMethodManager).isSoftInputVisible)
        assertSame(box, searchItem())
        assertTrue(box.isActionViewExpanded)
    }

    @Test
    fun theSearchShortcutInTheTrashKeepsTheFocusInTheSearchBox() {
        openNotesWithOneNote()
        val application: Simplenote = ApplicationProvider.getApplicationContext()
        val trashed: Note = application.mBuckets.notes.newObject("tablet-search-trashed")
        trashed.content = "A trashed note"
        trashed.creationDate = Calendar.getInstance()
        trashed.modificationDate = trashed.creationDate
        trashed.isDeleted = true
        trashed.save()
        controller.get().selectTrashTag()
        waitUntil("the Trash lists its note") { listedKeys() == listOf("tablet-search-trashed") }
        list().onNoteClick(list().mNotesAdapter.currentList.single().item, 0)
        waitUntil("the pane shows the trashed note") { paneNote()?.simperiumKey == "tablet-search-trashed" }
        settle()
        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON

        controller.get().onKeyUp(
            KeyEvent.KEYCODE_S,
            KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_S, 0, meta),
        )
        val searchView = searchItem().actionView as SearchView
        waitUntil("the search lists the other note") { listedKeys() == listOf("tablet-search-note") }
        settle()

        assertSame(searchView, searchItem().actionView)
        assertTrue(searchView.hasFocus())
        assertNull(paneNote())
    }

    private fun paneNote(): Note? = ReflectionHelpers.getField(controller.get(), "mCurrentNote")

    private fun listedKeys(): List<String> = list().mNotesAdapter.currentList.map { it.item.simperiumKey }

    @Test
    fun theNextAccountGetsNeitherTheSearchNorItsTextAsARecentOne() {
        openNotesWithOneNote()
        searchItem().expandActionView()
        (searchItem().actionView as SearchView).setQuery("note", false)
        waitUntil("the search lists the note") {
            list().searchQuery == "note" && list().mNotesAdapter.currentList.isNotEmpty()
        }
        settle()
        list().onNoteClick(list().mNotesAdapter.currentList.single().item, 0)
        waitUntil("the search is a recent one") { recentSearches() == listOf("note") }
        settle()

        mockStatic(AuthUtils::class.java).use { authUtils ->
            authUtils.`when`<Any> {
                AuthUtils.logOut(org.mockito.kotlin.any(), org.mockito.kotlin.any())
            }.thenAnswer { invocation ->
                invocation.getArgument<Runnable>(1).run()
                null
            }
            controller.get().startLoginActivity()
        }
        // The logout empties the store, and the returning login rebuilds the menu.
        preferences().apply { setRecentSearches(emptyList()) }.save()
        waitUntil("the recent searches are gone") { recentSearches().isEmpty() }
        controller.get().invalidateOptionsMenu()
        settle()

        assertEquals(emptyList<String>(), recentSearches())
        assertFalse(searchItem().isActionViewExpanded)
        assertFalse(list().isSearching)
    }

    private fun preferences(): Preferences {
        val application: Simplenote = ApplicationProvider.getApplicationContext()
        return application.mBuckets.preferences.get(Preferences.PREFERENCES_OBJECT_KEY)
    }

    // Empty until the preferences are stored.
    private fun recentSearches(): List<String> = runCatching { preferences().recentSearches }.getOrDefault(emptyList())

    private fun openNotesWithOneNote() {
        val application: Simplenote = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        val note: Note = application.mBuckets.notes.newObject("tablet-search-note")
        note.content = "A note"
        note.creationDate = Calendar.getInstance()
        note.modificationDate = note.creationDate
        note.save()
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the list shows the note") { list().mNotesAdapter.currentList.isNotEmpty() }
    }

    private fun openNotesWithTheNoteInThePane() {
        openNotesWithOneNote()
        waitUntil("the pane shows the note") { editor().text.toString() == "A note" }
        settle()
    }

    // The list rows use the note_content id too.
    private fun editor(): EditText = controller.get().supportFragmentManager
        .findFragmentByTag(NotesActivity.TAG_NOTE_EDITOR)!!.requireView().findViewById(R.id.note_content)

    private fun searchView(): SearchView = searchItem().actionView as SearchView

    private fun menuItem(id: Int): MenuItem =
        ReflectionHelpers.getField<Menu>(controller.get(), "mMenu").findItem(id)

    private fun list(): NoteListFragment = controller.get().getNoteListFragment()

    private fun searchItem(): MenuItem = ReflectionHelpers.getField(controller.get(), "mSearchMenuItem")

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("Timed out waiting until $what", System.currentTimeMillis() < deadline)
            idle()
            Thread.sleep(20)
        }
    }

    private fun settle() = repeat(25) {
        idle()
        Thread.sleep(20)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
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
