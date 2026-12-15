package com.automattic.simplenote

import android.os.Looper
import android.widget.EditText
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.viewmodels.NoteListViewModel
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

/**
 * A large screen in landscape shows the note list and the editor pane side by side. A resume refreshes the list
 * without selecting a note, so the pane keeps the note the user opened. When another device trashed or deleted
 * that note meanwhile, the list drops it, and the pane must move off it as a local trash does instead of showing
 * a note that is no longer in the list and can still be edited. The production Simplenote application runs,
 * because the editor loads its notes from the application's notes bucket. Robolectric's Bouncy Castle refuses
 * version 1 BKS key stores unless told otherwise, and the Simperium client loads one for its pinned certificates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletTrashedNoteTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>

    @Before
    fun storeNotes() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        // Newest first, so the list shows them in this order.
        saveNote(FIRST_KEY, FIRST_CONTENT, minutesAgo = 1)
        saveNote(SECOND_KEY, SECOND_CONTENT, minutesAgo = 2)
        saveNote(THIRD_KEY, THIRD_CONTENT, minutesAgo = 3)
        // Bucket.sync stores in the background, and the list only sees notes once they are stored.
        waitUntil("the notes are stored") {
            application.mBuckets.notes.count() == 3 &&
                storedContent(FIRST_KEY) == FIRST_CONTENT &&
                storedContent(SECOND_KEY) == SECOND_CONTENT &&
                storedContent(THIRD_KEY) == THIRD_CONTENT
        }
        settle()
    }

    @After
    fun closeNotes() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun aNoteTrashedElsewhereLeavesThePaneForTheNextNote() {
        openNotes()
        selectInList(SECOND_KEY)

        returnFromHome { trashInBucket(SECOND_KEY) }
        waitUntil("the pane leaves the trashed note") { paneKey() != SECOND_KEY }
        settle()

        assertEquals(listOf(FIRST_KEY, THIRD_KEY), listKeys())
        assertEquals(THIRD_KEY, paneKey())
        assertEquals(THIRD_CONTENT, paneText())
        assertEquals(THIRD_KEY, activatedKey())
    }

    @Test
    fun theLastNoteTrashedElsewhereLeavesThePaneForTheNoteBeforeIt() {
        openNotes()
        selectInList(THIRD_KEY)

        returnFromHome { trashInBucket(THIRD_KEY) }
        waitUntil("the pane leaves the trashed note") { paneKey() != THIRD_KEY }
        settle()

        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_CONTENT, paneText())
        assertEquals(SECOND_KEY, activatedKey())
    }

    @Test
    fun everyNoteTrashedElsewhereShowsThePlaceholder() {
        openNotes()

        returnFromHome { listOf(FIRST_KEY, SECOND_KEY, THIRD_KEY).forEach { trashInBucket(it) } }
        waitUntil("the pane shows the placeholder") { pane().isPlaceholderVisible() }
        settle()

        assertEquals(emptyList<String>(), listKeys())
        assertTrue(pane().isPlaceholderVisible())
        assertEquals(null, paneKey())
    }

    @Test
    fun anotherNoteTrashedElsewhereKeepsTheSelectedNote() {
        openNotes()
        selectInList(SECOND_KEY)

        returnFromHome { trashInBucket(THIRD_KEY) }
        waitUntil("the list drops the trashed note") { listKeys() == listOf(FIRST_KEY, SECOND_KEY) }
        settle()

        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_CONTENT, paneText())
        assertEquals(SECOND_KEY, activatedKey())
    }

    private fun openNotes() {
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the pane shows the first note") { paneKey() == FIRST_KEY && paneText() == FIRST_CONTENT }
        waitUntil("the list activates the first note") { activatedKey() == FIRST_KEY }
    }

    private fun selectInList(key: String) {
        val rows = noteListFragment().mNotesAdapter.currentList
        val position = rows.indexOfFirst { it.item.simperiumKey == key }
        noteListFragment().onNoteClick(rows[position].item, position)
        waitUntil("the pane shows $key") { paneKey() == key && activatedKey() == key }
    }

    // What a sync of a trash from another device leaves in the bucket.
    private fun trashInBucket(key: String) {
        val note: Note = application.mBuckets.notes.get(key)
        note.isDeleted = true
        note.save()
        waitUntil("$key is stored as trashed") {
            runCatching { application.mBuckets.notes.get(key).isDeleted }.getOrDefault(false)
        }
    }

    // The user presses Home, the note list changes on another device, and the user comes back.
    private fun returnFromHome(whileAway: () -> Unit) {
        val refreshesBefore = refreshSequence()
        // The pane's pause autosave runs before the activity stops, as it does on a device.
        controller.pause()
        idle()
        controller.stop()
        settle()
        whileAway()
        settle()
        controller.restart().resume()
        // The list's own resume refresh and the one the tags stream's first emission asks for.
        waitUntil("the list refreshed for the resume and the tags") { refreshSequence() >= refreshesBefore + 2 }
        settle()
    }

    private fun saveNote(key: String, content: String, minutesAgo: Int) {
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = content
        note.creationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -minutesAgo) }
        note.modificationDate = note.creationDate
        note.save()
    }

    private fun noteListFragment(): NoteListFragment = controller.get().getNoteListFragment()

    private fun pane(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun paneKey(): String? = ReflectionHelpers.getField<Note?>(pane(), "mNote")?.simperiumKey

    private fun paneText(): String = ReflectionHelpers.getField<EditText>(pane(), "mContentEditText").text.toString()

    private fun listKeys(): List<String> = noteListFragment().mNotesAdapter.currentList.map { it.item.simperiumKey }

    private fun activatedKey(): String? =
        noteListFragment().mNotesAdapter.currentList.singleOrNull { it.isActivated }?.item?.simperiumKey

    private fun refreshSequence(): Long {
        val viewModel: NoteListViewModel = ReflectionHelpers.getField(noteListFragment(), "mViewModel")
        return ReflectionHelpers.getField(viewModel, "refreshSequence")
    }

    // Null until the bucket's background store has written the note.
    private fun storedContent(key: String): String? =
        runCatching { application.mBuckets.notes.get(key).content }.getOrNull()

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
            if (condition()) {
                return
            }

            Thread.sleep(20)
        }

        throw AssertionError("Timed out waiting until $what (${screenState()})")
    }

    private fun screenState(): String {
        if (!::controller.isInitialized) {
            return "no activity"
        }

        return runCatching {
            val viewModel: NoteListViewModel = ReflectionHelpers.getField(noteListFragment(), "mViewModel")
            val update = viewModel.noteList.value
            "list=${listKeys()} activated=${activatedKey()} pane=${paneKey()} " +
                "placeholder=${pane().isPlaceholderVisible()} refreshes=${refreshSequence()} " +
                "lastUpdateFromNav=${update?.isFromNavSelect} lastUpdateItems=${update?.items?.size}"
        }.getOrElse { "state unavailable: $it" }
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val SETTLE_MILLIS = 1_500L
        private const val FIRST_KEY = "tablet-trashed-first-note"
        private const val SECOND_KEY = "tablet-trashed-second-note"
        private const val THIRD_KEY = "tablet-trashed-third-note"
        private const val FIRST_CONTENT = "First note"
        private const val SECOND_CONTENT = "Second note"
        private const val THIRD_CONTENT = "Third note"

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
