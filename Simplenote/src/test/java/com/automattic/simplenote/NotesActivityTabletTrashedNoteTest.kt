package com.automattic.simplenote

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.SeekBar
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.google.android.material.navigation.NavigationView
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

/**
 * A large screen in landscape shows the note list and the editor pane side by side. A resume refreshes the list
 * without selecting a note, so the pane keeps the note the user opened. When another device trashed or deleted
 * that note meanwhile, the list drops it, and the pane must move off it as a local trash does instead of showing
 * a note that is no longer in the list and can still be edited. A sheet opened for the old note must not act on
 * the new one, and an editor the user is typing in must not change notes under the cursor. A note that only
 * leaves the list because of a search or the selected tag stays. The production Simplenote application runs,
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

    @Test
    fun aRestoreFromHistoryOpenBeforeThePaneMovedLeavesTheNewNoteUnchanged() {
        openNotes()
        selectInList(SECOND_KEY)
        val sheet = previewOlderRevisionOfThePaneNote(SECOND_KEY)
        assertEquals(OLDER_REVISION, paneText())

        trashWhileOnScreen(SECOND_KEY)
        waitUntil("the pane leaves the trashed note") { paneKey() != SECOND_KEY }
        settle()
        assertEquals(THIRD_KEY, paneKey())

        // The user picks a revision and restores it if the sheet is still there; a closed one can only call late.
        if (sheet.isAdded) {
            sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress = 1
            idle()
            sheet.requireDialog().findViewById<View>(R.id.restore_history_button).performClick()
        } else {
            pane().onHistoryRestoreClicked()
        }
        settle()

        assertEquals(THIRD_CONTENT, storedContent(THIRD_KEY))
        assertEquals(THIRD_CONTENT, paneText())
        assertFalse(sheet.isAdded)
    }

    @Test
    fun cancellingHistoryAfterThePaneLostItsLastNoteDoesNotCrash() {
        openNotes()
        trashInBucket(SECOND_KEY)
        trashInBucket(THIRD_KEY)
        waitUntil("the list keeps only the open note") { listKeys() == listOf(FIRST_KEY) }
        settle()
        val sheet = previewOlderRevisionOfThePaneNote(FIRST_KEY)

        trashWhileOnScreen(FIRST_KEY)
        waitUntil("the pane shows the placeholder") { pane().isPlaceholderVisible() }
        settle()

        if (sheet.isAdded) {
            sheet.requireDialog().findViewById<View>(R.id.cancel_history_button).performClick()
        } else {
            pane().onHistoryCancelClicked()
            pane().onHistoryDismissed()
        }
        settle()

        assertTrue(pane().isPlaceholderVisible())
        assertEquals(null, paneKey())
        assertFalse(sheet.isAdded)
    }

    @Test
    fun publishingFromAShareSheetOpenBeforeThePaneMovedPublishesNothing() {
        openNotes()
        selectInList(SECOND_KEY)
        goOnline()
        pane().shareNote()
        idle()
        val sheet: ShareBottomSheetDialog = ReflectionHelpers.getField(pane(), "mShareBottomSheet")
        assertTrue(sheet.isAdded)

        trashWhileOnScreen(SECOND_KEY)
        waitUntil("the pane leaves the trashed note") { paneKey() != SECOND_KEY }
        settle()
        assertEquals(THIRD_KEY, paneKey())

        // The user taps Publish if the sheet is still there; a closed one can only call late.
        if (sheet.isAdded) {
            sheet.requireDialog().findViewById<View>(R.id.share_publish_button).performClick()
        } else {
            pane().onSharePublishClicked()
        }
        settle()

        assertFalse(isMarkedForPublishing(THIRD_KEY))
        assertFalse(isMarkedForPublishing(SECOND_KEY))
        assertFalse(sheet.isAdded)

        // A share sheet opened for the new note still publishes it.
        pane().shareNote()
        idle()
        assertTrue(sheet.isAdded)
        sheet.requireDialog().findViewById<View>(R.id.share_publish_button).performClick()
        waitUntil("the new note is stored as published") { isMarkedForPublishing(THIRD_KEY) }
        assertFalse(isMarkedForPublishing(SECOND_KEY))
    }

    @Test
    fun aNoteTrashedByASyncWhileTypingKeepsTheTypingOutOfOtherNotes() {
        openNotes()
        selectInList(SECOND_KEY)
        typeInPane(TYPED_CONTENT)

        trashWhileOnScreen(SECOND_KEY)
        waitUntil("the pane leaves the trashed note") { paneKey() != SECOND_KEY }
        settle()
        // The user keeps typing.
        editor().append(MORE_TYPING)
        runAutosave()

        assertEquals(FIRST_CONTENT, storedContent(FIRST_KEY))
        assertEquals(THIRD_CONTENT, storedContent(THIRD_KEY))
        assertEquals(TYPED_CONTENT, storedContent(SECOND_KEY))
        assertEquals(3, application.mBuckets.notes.count())
        assertTrue(pane().isPlaceholderVisible())
        assertEquals(null, activatedKey())
    }

    @Test
    fun aNoteDeletedElsewhereLeavesThePaneForTheNextNote() {
        openNotes()
        selectInList(SECOND_KEY)

        returnFromHome { deleteInBucket(SECOND_KEY) }
        waitUntil("the pane leaves the deleted note") { paneKey() != SECOND_KEY }
        settle()

        assertEquals(listOf(FIRST_KEY, THIRD_KEY), listKeys())
        assertEquals(THIRD_KEY, paneKey())
        assertEquals(THIRD_CONTENT, paneText())
    }

    @Test
    fun aNoteDeletedByASyncWhileTypingKeepsTheTypingInANewNote() {
        openNotes()
        selectInList(SECOND_KEY)
        typeInPane(TYPED_CONTENT)

        deleteWhileOnScreen(SECOND_KEY)
        waitUntil("the pane leaves the deleted note") { paneKey() != SECOND_KEY }
        settle()
        editor().append(MORE_TYPING)
        runAutosave()

        assertEquals(FIRST_CONTENT, storedContent(FIRST_KEY))
        assertEquals(THIRD_CONTENT, storedContent(THIRD_KEY))
        assertEquals(null, storedContent(SECOND_KEY))
        assertNotNull(storedNoteKeyWithContent(TYPED_CONTENT))
        assertTrue(pane().isPlaceholderVisible())
    }

    @Test
    fun aNoteThatTheSearchLeavesOutStaysInThePane() {
        openNotes()
        selectInList(SECOND_KEY)

        val refreshesBefore = refreshSequence()
        noteListFragment().searchNotes(SEARCH_QUERY, true)
        waitUntil("the search leaves out the open note") {
            refreshSequence() > refreshesBefore && SECOND_KEY !in listKeys()
        }
        // A foreground sync refreshes the list while the search shows.
        controller.get().onNotesChanged()
        settle()

        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_CONTENT, paneText())
        assertFalse(pane().isPlaceholderVisible())
    }

    @Test
    fun aNoteThatLeavesTheSelectedTagStaysInThePane() {
        TagUtils.createTagIfMissing(application.mBuckets.tags, TAG)
        listOf(FIRST_KEY, SECOND_KEY, THIRD_KEY).forEach { key ->
            val note: Note = application.mBuckets.notes.get(key)
            note.setTagString(TAG)
            note.save()
        }
        waitUntil("the notes are tagged") {
            listOf(FIRST_KEY, SECOND_KEY, THIRD_KEY).all { storedTags(it) == listOf(TAG) } &&
                application.mBuckets.tags.count() == 1
        }
        openNotes()
        selectTagInDrawer(TAG)
        selectInList(SECOND_KEY)

        val note: Note = application.mBuckets.notes.get(SECOND_KEY)
        note.setTagString("")
        note.save()
        waitUntil("the tag drops the second note") { listKeys() == listOf(FIRST_KEY, THIRD_KEY) }
        settle()

        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_CONTENT, paneText())
        assertFalse(pane().isPlaceholderVisible())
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

    // Two older revisions of the pane's note, with the slider on the oldest, as the history sheet shows them.
    private fun previewOlderRevisionOfThePaneNote(key: String): HistoryBottomSheetDialog {
        val pane = pane()
        val sheet: HistoryBottomSheetDialog = ReflectionHelpers.getField(pane, "mHistoryBottomSheet")
        sheet.show(pane.parentFragmentManager, ReflectionHelpers.getField<Note>(pane, "mNote"))
        val revisions = listOf(OLDER_REVISION, NEWER_REVISION).map { content ->
            Note(key).apply {
                this.content = content
                modificationDate = Calendar.getInstance()
            }
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(revisions))
        sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress = 0
        idle()
        return sheet
    }

    // The user puts the cursor in the pane and types; the autosave has not run yet.
    private fun typeInPane(text: String) {
        val editor = editor()
        editor.requestFocus()
        editor.setText(text)
        assertTrue(editor.hasFocus())
    }

    // What a foreground sync does: the bucket changes while the notes screen shows, and the list refreshes.
    private fun trashWhileOnScreen(key: String) {
        trashInBucket(key)
        controller.get().onNotesChanged()
    }

    private fun deleteWhileOnScreen(key: String) {
        deleteInBucket(key)
        controller.get().onNotesChanged()
    }

    // What a sync of a delete from another device, e.g. an emptied trash, leaves in the bucket.
    private fun deleteInBucket(key: String) {
        val note: Note = application.mBuckets.notes.get(key)
        note.delete()
        waitUntil("$key is deleted") { storedContent(key) == null }
    }

    private fun selectTagInDrawer(tag: String) {
        val menu = controller.get().findViewById<NavigationView>(R.id.navigation_view).menu
        waitUntil("the drawer lists the tag") {
            (0 until menu.size()).any { menu.getItem(it).title.toString() == tag }
        }
        val item = (0 until menu.size()).map { menu.getItem(it) }.first { it.title.toString() == tag }
        menu.performIdentifierAction(item.itemId, 0)
        waitUntil("the list shows the tag's notes") { activatedKey() != null && listKeys().size == 3 }
        settle()
    }

    // NetworkUtils reads NetworkCapabilities, and Robolectric's default network has none.
    private fun goOnline() {
        listOf<Context>(application, controller.get()).forEach { context ->
            val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val online = ShadowNetworkCapabilities.newInstance()
            shadowOf(online).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, online)
        }
        assertTrue(NetworkUtils.isNetworkAvailable(controller.get()))
    }

    private fun runAutosave() {
        ReflectionHelpers.getField<Runnable>(pane(), "mAutoSaveRunnable").run()
        settle()
    }

    private fun editor(): EditText = ReflectionHelpers.getField(pane(), "mContentEditText")

    private fun storedTags(key: String): List<String>? =
        runCatching { application.mBuckets.notes.get(key).tags.toList() }.getOrNull()

    private fun storedNoteKeyWithContent(content: String): String? {
        val cursor = application.mBuckets.notes.allObjects()
        try {
            while (cursor.moveToNext()) {
                val note = cursor.getObject()
                if (note.content == content) {
                    return note.simperiumKey
                }
            }
        } finally {
            cursor.close()
        }
        return null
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

    private fun paneText(): String = editor().text.toString()

    private fun listKeys(): List<String> = noteListFragment().mNotesAdapter.currentList.map { it.item.simperiumKey }

    private fun activatedKey(): String? =
        noteListFragment().mNotesAdapter.currentList.singleOrNull { it.isActivated }?.item?.simperiumKey

    private fun refreshSequence(): Long {
        val viewModel: NoteListViewModel = ReflectionHelpers.getField(noteListFragment(), "mViewModel")
        return ReflectionHelpers.getField(viewModel, "refreshSequence")
    }

    // Publishing stores the published system tag; the server adds the URL that Note.isPublished also needs.
    private fun isMarkedForPublishing(key: String): Boolean = runCatching {
        val tags = application.mBuckets.notes.get(key).getSystemTags()
        (0 until tags.length()).any { tags.optString(it) == Note.PUBLISHED_TAG }
    }.getOrDefault(false)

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
        private const val OLDER_REVISION = "Second note, oldest revision"
        private const val NEWER_REVISION = "Second note, newer revision"
        private const val TYPED_CONTENT = "Second note, typed in the pane"
        private const val MORE_TYPING = " and more"
        private const val SEARCH_QUERY = "Third"
        private const val TAG = "work"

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
