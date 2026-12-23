package com.automattic.simplenote

import android.content.DialogInterface
import android.content.res.Configuration
import android.os.Looper
import android.view.MenuItem
import android.view.ActionMode
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.navigation.NavigationView
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

/**
 * Selecting notes in the trash, to restore or permanently delete them. The production Simplenote application runs, so
 * that the list, the two-pane editor and the delete read and write a real notes bucket.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTrashSelectionTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun aNoteRestoredElsewhereWhileTheDialogIsOpenSurvives() {
        openTrash()
        select(FIRST_KEY, SECOND_KEY)
        chooseDeletePermanently()

        restoreInBucket(SECOND_KEY)
        confirm()
        waitUntil("the first note is deleted") { stored(FIRST_KEY) == null }
        settle()

        assertEquals("Second note", stored(SECOND_KEY)?.content)
        assertFalse(stored(SECOND_KEY)!!.isDeleted)
    }

    @Test
    fun rotatingKeepsTheSelectionAndDeletesNothingElse() {
        openTrash()
        select(FIRST_KEY, SECOND_KEY)
        chooseDeletePermanently()

        rotate("+land", Configuration.ORIENTATION_LANDSCAPE)
        assertEquals(setOf(FIRST_KEY, SECOND_KEY), list().selectedNoteKeys.toSet())
        assertEquals(3, application.mBuckets.notes.count())
        confirm()

        waitUntil("the selected notes are deleted") { stored(FIRST_KEY) == null && stored(SECOND_KEY) == null }
        settle()
        assertEquals("Third note", stored(THIRD_KEY)?.content)
    }

    @Test
    @Config(qualifiers = "large-land")
    fun deletingTheOpenNoteMovesThePaneToTheNextOne() {
        openTrash()
        openInPane(SECOND_KEY)
        select(SECOND_KEY)
        chooseDeletePermanently()
        val delete = holdDeletes()
        confirm()

        // The pane leaves the note before it is gone, so that it isn't taken for a delete on another device.
        assertNull(paneKey())
        delete.complete(Unit)
        waitUntil("the note is deleted") { stored(SECOND_KEY) == null }
        waitUntil("the pane shows the next note") { paneKey() == THIRD_KEY }
        settle()

        assertEquals(listOf(FIRST_KEY, THIRD_KEY), listKeys())
        assertEquals("Third note", paneText())
        assertEquals(emptyList<String>(), snackbarTexts())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun aNoteOpenedWhileTheDeleteRunsStaysInThePane() {
        openTrash()
        openInPane(SECOND_KEY)
        select(SECOND_KEY)
        chooseDeletePermanently()
        val delete = holdDeletes()
        confirm()

        openInPane(FIRST_KEY)
        delete.complete(Unit)
        waitUntil("the note is deleted") { stored(SECOND_KEY) == null }
        settle()

        assertEquals(FIRST_KEY, paneKey())
        assertEquals("First note", paneText())
    }

    @Test
    fun aNoteFoundBySearchingInTheTrashIsOfferedForTheTrashNotForRestoring() {
        val note: Note = application.mBuckets.notes.newObject(LIVE_KEY)
        note.content = "Live note"
        note.save()
        openTrash()
        search()
        waitUntil("the search shows the live note") { listKeys() == listOf(LIVE_KEY) }

        select(LIVE_KEY)

        val menu = ReflectionHelpers.getField<ActionMode>(list(), "actionMode").menu
        assertEquals(application.getString(R.string.trash), menu.findItem(R.id.menu_trash).title)
        assertTrue(menu.findItem(R.id.menu_pin).isVisible)
        assertTrue(menu.findItem(R.id.menu_link).isVisible)
        assertFalse(menu.findItem(R.id.menu_delete).isVisible)
        chooseFromSelectionMenu(R.id.menu_trash)
        waitUntil("the note is in the trash") { stored(LIVE_KEY)?.isDeleted == true }
    }

    @Test
    @Config(qualifiers = "large-land")
    fun deletingOtherNotesKeepsTheOpenOneInThePane() {
        openTrash()
        openInPane(SECOND_KEY)
        select(FIRST_KEY, THIRD_KEY)
        chooseDeletePermanently()
        confirm()

        waitUntil("the notes are deleted") { stored(FIRST_KEY) == null && stored(THIRD_KEY) == null }
        waitUntil("the pane still shows the open note") { paneKey() == SECOND_KEY && paneText() == "Second note" }
        settle()

        assertEquals(listOf(SECOND_KEY), listKeys())
    }

    @Test
    @Config(qualifiers = "large-land")
    fun restoringTheOpenNoteMovesThePaneToTheNextTrashedNote() {
        openTrash()
        openInPane(SECOND_KEY)
        select(SECOND_KEY)

        chooseFromSelectionMenu(R.id.menu_trash)
        waitUntil("the note is restored") { stored(SECOND_KEY)?.isDeleted == false }
        waitUntil("the pane shows the next trashed note") { paneKey() == THIRD_KEY }
        settle()

        assertEquals(listOf(FIRST_KEY, THIRD_KEY), listKeys())
        assertEquals("Third note", paneText())
        assertEquals("Second note", stored(SECOND_KEY)?.content)
        assertEquals(emptyList<String>(), snackbarTexts())
    }

    @Test
    fun theNewNoteButtonReturnsFromTheTrashThroughTheDrawer() {
        openTrash()
        assertNewNoteButton(shown = false)

        selectInDrawer(TagsAdapter.ALL_NOTES_ID)

        assertNewNoteButton(shown = true)
    }

    @Test
    fun theNewNoteButtonReturnsWhenALinkLeavesTheTrash() {
        openTrash()

        controller.get().selectDefaultTag()
        settle()

        assertNewNoteButton(shown = true)
    }

    @Test
    fun theNewNoteButtonStaysHiddenInTheTrashAfterASearch() {
        openTrash()

        search()
        assertNewNoteButton(shown = false)
        leaveSearch()

        assertNewNoteButton(shown = false)
    }

    @Test
    fun theNewNoteButtonReturnsAfterASearchThatALinkTookOutOfTheTrash() {
        openTrash()
        search()

        controller.get().selectDefaultTag()
        settle()
        assertNewNoteButton(shown = false)
        leaveSearch()

        assertNewNoteButton(shown = true)
    }

    private fun openTrash() {
        saveTrashedNote(FIRST_KEY, "First note", minutesAgo = 1)
        saveTrashedNote(SECOND_KEY, "Second note", minutesAgo = 2)
        saveTrashedNote(THIRD_KEY, "Third note", minutesAgo = 3)
        waitUntil("the notes are stored") {
            listOf(FIRST_KEY, SECOND_KEY, THIRD_KEY).all { stored(it)?.content?.isNotEmpty() == true }
        }
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        settle()
        selectInDrawer(TagsAdapter.TRASH_ID)
        waitUntil("the list shows the trash") { listKeys().size == 3 }
        settle()
    }

    private fun saveTrashedNote(key: String, content: String, minutesAgo: Int) {
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = content
        note.creationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -minutesAgo) }
        note.modificationDate = note.creationDate
        note.isDeleted = true
        note.save()
    }

    // What a sync of a restore on another device leaves in the bucket.
    private fun restoreInBucket(key: String) {
        val note: Note = application.mBuckets.notes.get(key)
        note.isDeleted = false
        note.save()
        waitUntil("$key is stored as restored") { stored(key)?.isDeleted == false }
        controller.get().onNotesChanged()
        settle()
    }

    private fun stored(key: String): Note? = runCatching { application.mBuckets.notes.get(key) }.getOrNull()

    private fun selectInDrawer(id: Long) = selectInDrawer(id.toInt())

    private fun selectInDrawer(id: Int) {
        controller.get().findViewById<NavigationView>(R.id.navigation_view).menu.performIdentifierAction(id, 0)
        settle()
    }

    private fun list(): NoteListFragment = controller.get().getNoteListFragment()

    private fun listKeys(): List<String> = list().mNotesAdapter.currentList.map { it.item.simperiumKey }

    private fun position(key: String) = listKeys().indexOf(key)

    private fun openInPane(key: String) {
        val position = position(key)
        list().onNoteClick(list().mNotesAdapter.currentList[position].item, position)
        waitUntil("the pane shows $key") { paneKey() == key }
        settle()
    }

    private fun select(vararg keys: String) {
        keys.forEachIndexed { index, key ->
            val position = position(key)
            val item = list().mNotesAdapter.currentList[position].item
            if (index == 0) {
                assertTrue(list().onNoteLongClick(item, position))
            } else {
                list().onNoteClick(item, position)
            }
            idle()
        }
    }

    private fun chooseFromSelectionMenu(id: Int) {
        val actionMode: ActionMode = ReflectionHelpers.getField(list(), "actionMode")
        assertTrue(list().onActionItemClicked(actionMode, actionMode.menu.findItem(id)))
        idle()
    }

    private fun chooseDeletePermanently() = chooseFromSelectionMenu(R.id.menu_delete)

    private fun confirm() {
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
    }

    // The list's deletes from now on wait until the returned deferred completes, as on a slow store.
    private fun holdDeletes(): CompletableDeferred<Unit> {
        val viewModel: NoteListViewModel = ReflectionHelpers.getField(list(), "mViewModel")
        val real: NotesRepository = ReflectionHelpers.getField(viewModel, "notesRepository")
        val release = CompletableDeferred<Unit>()
        val held = object : NotesRepository by real {
            override suspend fun permanentlyDelete(key: String) {
                release.await()
                real.permanentlyDelete(key)
            }
        }
        ReflectionHelpers.setField(viewModel, "notesRepository", held)
        return release
    }

    private fun rotate(qualifiers: String, orientation: Int) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        controller.configurationChange()
        assertEquals(orientation, controller.get().resources.configuration.orientation)
        settle()
    }

    private fun search() {
        val item = ReflectionHelpers.getField<MenuItem>(controller.get(), "mSearchMenuItem")
        item.expandActionView()
        (item.actionView as SearchView).setQuery("note", true)
        settle()
    }

    // The toolbar's Up arrow and the Back gesture both collapse the search this way.
    private fun leaveSearch() {
        ReflectionHelpers.getField<MenuItem>(controller.get(), "mSearchMenuItem").collapseActionView()
        settle()
    }

    private fun assertNewNoteButton(shown: Boolean) {
        val root = list().requireView()
        assertEquals(shown, root.findViewById<FloatingActionButton>(R.id.fab_button).isOrWillBeShown)
        assertEquals(shown, root.findViewById<View>(android.R.id.list).paddingBottom > 0)
    }

    private fun pane(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun paneKey(): String? = ReflectionHelpers.getField<Note?>(pane(), "mNote")?.simperiumKey

    private fun paneText(): String =
        ReflectionHelpers.getField<TextView>(pane(), "mContentEditText").text.toString()

    private fun snackbarTexts(): List<String> {
        val view: View? = controller.get().window.decorView.findViewById(
            com.google.android.material.R.id.snackbar_text
        )
        return listOfNotNull((view as TextView?)?.text?.toString())
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    // Lets the list query, a selection it triggers and the pane's note load run on their background threads.
    private fun settle() {
        val deadline = System.currentTimeMillis() + SETTLE_MILLIS
        while (System.currentTimeMillis() < deadline) {
            idle()
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (runCatching(condition).getOrDefault(false)) {
                return
            }
            Thread.sleep(20)
        }
        val state = runCatching { "list=${listKeys()} pane=${runCatching { paneKey() }.getOrNull()}" }
        throw AssertionError("Timed out waiting until $what (${state.getOrNull()})")
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val SETTLE_MILLIS = 1_000L
        private const val FIRST_KEY = "trash-first-note"
        private const val SECOND_KEY = "trash-second-note"
        private const val THIRD_KEY = "trash-third-note"
        private const val LIVE_KEY = "live-note"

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
