package com.automattic.simplenote

import android.os.Looper
import android.view.MenuItem
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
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
    fun aSearchBoxOpenedAgainKeepsWhatIsSearchedFor() {
        openNotesWithOneNote()
        // Searching with no box open, as when the menu is rebuilt under a search.
        list().searchNotes("note", true)

        controller.get().invalidateOptionsMenu()
        repeat(10) { idle() }

        assertTrue(searchItem().isActionViewExpanded)
        assertEquals("note", list().searchQuery)
    }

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
