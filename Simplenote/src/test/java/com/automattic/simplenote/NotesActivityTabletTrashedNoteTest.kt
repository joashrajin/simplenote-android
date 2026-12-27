package com.automattic.simplenote

import android.content.Context
import android.content.DialogInterface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.google.android.material.navigation.NavigationView
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar
import java.util.concurrent.Executor

/**
 * A large screen in landscape shows the note list and the editor pane side by side. A resume refreshes the list
 * without selecting a note, so the pane keeps the note the user opened. When another device trashed or deleted
 * that note meanwhile, the list drops it, and the pane must move off it as a local trash does instead of showing
 * a note that is no longer in the list and can still be edited. A sheet or a publish started for the old note
 * must not act on the new one, and an editor the user is typing in must not change notes under the cursor. A
 * note that only leaves the list because of a search or the selected tag stays, and emptying the trash here is
 * not taken for a delete on another device. The production Simplenote application runs,
 * because the editor loads its notes from the application's notes bucket. Robolectric's Bouncy Castle refuses
 * version 1 BKS key stores unless told otherwise, and the Simperium client loads one for its pinned certificates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletTrashedNoteTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>
    private var heldStore: HeldStore? = null
    private var heldRepository: HeldRepository? = null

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
        heldStore?.let { store ->
            store.release()
            ReflectionHelpers.setField(application.mBuckets.notes, "mExecutor", store.original)
        }
        heldRepository?.releaseAll()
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
    fun theListRefreshingBeforeATrashHereReportsBackLeavesTheNextNoteOpen() {
        openNotes()
        selectInList(FIRST_KEY)

        trashHereWithTheListFirst(FIRST_KEY)

        assertEquals(listOf(SECOND_KEY, THIRD_KEY), listKeys())
        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_CONTENT, paneText())
        assertEquals(SECOND_KEY, activatedKey())
    }

    @Test
    fun theListRefreshingBeforeATrashOfTheLastNoteReportsBackLeavesTheNoteBeforeIt() {
        openNotes()
        selectInList(THIRD_KEY)

        trashHereWithTheListFirst(THIRD_KEY)

        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_CONTENT, paneText())
        assertEquals(SECOND_KEY, activatedKey())
    }

    @Test
    fun theListRefreshingBeforeATrashOfOneOfTwoNotesReportsBackShowsTheOtherNote() {
        openNotes()
        trashInBucket(THIRD_KEY)
        controller.get().onNotesChanged()
        waitUntil("the list drops the third note") { listKeys() == listOf(FIRST_KEY, SECOND_KEY) }
        selectInList(FIRST_KEY)

        trashHereWithTheListFirst(FIRST_KEY)

        assertFalse(pane().isPlaceholderVisible())
        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_CONTENT, paneText())
        assertEquals(SECOND_KEY, activatedKey())
    }

    @Test
    fun theListRefreshingBeforeATrashOfTheNoteBeingTypedInKeepsTheTypingInTheTrash() {
        openNotes()
        selectInList(SECOND_KEY)
        typeInPane(TYPED_CONTENT)

        trashHereWithTheListFirst(SECOND_KEY)

        assertEquals(THIRD_KEY, paneKey())
        assertEquals(THIRD_CONTENT, paneText())
        assertEquals(TYPED_CONTENT, storedContent(SECOND_KEY))
        assertTrue(application.mBuckets.notes.get(SECOND_KEY).isDeleted)
        assertEquals(THIRD_CONTENT, storedContent(THIRD_KEY))
        val elsewhere = application.getString(R.string.note_trashed_elsewhere_while_editing)
        assertFalse(ShadowToast.shownToastCount() > 0 && ShadowToast.getTextOfLatestToast() == elsewhere)
    }

    @Test
    fun theListRefreshingBeforeARestoreHereReportsBackLeavesTheNextTrashedNoteOpen() {
        openNotes()
        trashInBucket(FIRST_KEY)
        trashInBucket(SECOND_KEY)
        selectTrashInDrawer(trashedNotes = 2)
        selectInList(FIRST_KEY)

        trashHereWithTheListFirst(FIRST_KEY, trashed = false)

        assertEquals(listOf(SECOND_KEY), listKeys())
        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_CONTENT, paneText())
        assertEquals(SECOND_KEY, activatedKey())
    }

    @Test
    fun aNoteTappedBeforeATrashHereReportsBackStaysOpen() {
        openNotes()
        selectInList(FIRST_KEY)

        trashHereWithTheListFirst(FIRST_KEY) { selectInList(THIRD_KEY) }

        assertEquals(THIRD_KEY, paneKey())
        assertEquals(THIRD_CONTENT, paneText())
        assertEquals(THIRD_KEY, activatedKey())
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
            HistorySheetRobot(sheet).moveTo(1)
            idle()
            HistorySheetRobot(sheet).tapRestore()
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
            HistorySheetRobot(sheet).tapCancel()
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
        val sheet = pane().parentFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG) as ShareBottomSheetDialog
        assertTrue(sheet.isAdded)

        trashWhileOnScreen(SECOND_KEY)
        waitUntil("the pane leaves the trashed note") { paneKey() != SECOND_KEY }
        settle()
        assertEquals(THIRD_KEY, paneKey())

        // The user taps Publish if the sheet is still there; a closed one can only call late.
        if (sheet.isAdded) {
            ShareSheetRobot(sheet).tap(ShareRow.PUBLISH)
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
        val nextSheet =
            pane().parentFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG) as ShareBottomSheetDialog
        assertTrue(nextSheet.isAdded)
        ShareSheetRobot(nextSheet).tap(ShareRow.PUBLISH)
        waitUntil("the new note is stored as published") { isMarkedForPublishing(THIRD_KEY) }
        assertFalse(isMarkedForPublishing(SECOND_KEY))
    }

    @Test
    fun aPublishResultAfterThePaneMovedCannotPublishTheNewNote() {
        openNotes()
        selectInList(SECOND_KEY)
        goOnline()
        pane().shareNote()
        idle()
        val sheet = pane().parentFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG) as ShareBottomSheetDialog
        ShareSheetRobot(sheet).tap(ShareRow.PUBLISH)
        waitUntil("the open note is stored as published") { isMarkedForPublishing(SECOND_KEY) }
        settle()

        trashWhileOnScreen(SECOND_KEY)
        waitUntil("the pane leaves the trashed note") { paneKey() != SECOND_KEY }
        settle()
        assertEquals(THIRD_KEY, paneKey())
        // The new note changes on the network, as any sync of it does, and the user taps the snackbar's Undo or
        // Retry if one shows.
        pane().onNoteModifiedRemotely(application.mBuckets.notes.get(THIRD_KEY))
        // Before a short snackbar times out.
        idle()
        snackbarActions().forEach { it.performClick() }
        settle()

        assertFalse(isMarkedForPublishing(THIRD_KEY))
        assertFalse(isMarkedForPublishing(FIRST_KEY))
    }

    @Test
    fun emptyingTheTrashWithANoteOpenNeverOpensANoteBeingPurged() {
        // Trashed in this order, so the purge removes the open note before the others.
        listOf(SECOND_KEY, THIRD_KEY, FIRST_KEY).forEach { trashInBucket(it) }
        openNotes(firstKey = null)
        selectTrashInDrawer()
        selectInList(SECOND_KEY)

        val store = holdNotesStore()
        emptyTrashFromMenu()
        waitUntil("the purge asked to remove every trashed note") { store.heldCount() >= 3 }
        settle()
        // Simperium removes the notes one at a time, and a refresh can arrive after each one.
        val openedDuringPurge = mutableListOf<String>()
        var steps = 0
        while (steps < MAX_PURGE_STEPS && store.runNext()) {
            controller.get().onNotesChanged()
            settle()
            paneKey()?.let { openedDuringPurge.add(it) }
            steps++
        }
        store.release()
        settle()

        assertEquals(emptyList<String>(), openedDuringPurge)
        assertEquals(0, application.mBuckets.notes.count())
        assertTrue(pane().isPlaceholderVisible())
        assertEquals(null, paneKey())
        assertEquals(null, activatedKey())
        assertEquals(null, currentNoteOfTheActivity())
    }

    @Test
    fun anUpdateHeldDuringHistoryIsNotShownOverThePlaceholder() {
        openNotes()
        trashInBucket(SECOND_KEY)
        trashInBucket(THIRD_KEY)
        waitUntil("the list keeps only the open note") { listKeys() == listOf(FIRST_KEY) }
        settle()
        previewOlderRevisionOfThePaneNote(FIRST_KEY)

        // A sync of an edit from another device: Simperium asks the editor first, stores the note, then reports it.
        val bucket = application.mBuckets.notes
        val incoming: Note = bucket.get(FIRST_KEY)
        incoming.content = REMOTE_CONTENT
        pane().onBeforeUpdateObject(bucket, incoming)
        incoming.save()
        waitUntil("the remote edit is stored") { storedContent(FIRST_KEY) == REMOTE_CONTENT }
        pane().onNoteModifiedRemotely(bucket.get(FIRST_KEY))
        idle()
        assertTrue(ReflectionHelpers.getField<Boolean>(pane(), "mHasRemoteUpdateDuringHistory"))
        assertEquals(OLDER_REVISION, paneText())

        trashWhileOnScreen(FIRST_KEY)
        waitUntil("the pane shows the placeholder") { pane().isPlaceholderVisible() }
        settle()

        assertTrue(pane().isPlaceholderVisible())
        assertEquals(null, paneKey())
        assertEquals("", paneText())
        assertEquals(null, currentNoteOfTheActivity())
    }

    @Test
    fun anUpdateHeldDuringHistoryIsNotSavedBackWhenThePaneMoves() {
        openNotes()
        selectInList(SECOND_KEY)
        previewOlderRevisionOfThePaneNote(SECOND_KEY)
        assertEquals(false, storedMarkdown(SECOND_KEY))
        val modifiedBefore = storedModification(SECOND_KEY)

        // Another device turns Markdown on for the note while History shows one of its revisions.
        val bucket = application.mBuckets.notes
        val incoming: Note = bucket.get(SECOND_KEY)
        incoming.isMarkdownEnabled = true
        pane().onBeforeUpdateObject(bucket, incoming)
        incoming.save()
        waitUntil("the remote Markdown change is stored") { storedMarkdown(SECOND_KEY) == true }
        pane().onNoteModifiedRemotely(bucket.get(SECOND_KEY))
        idle()
        assertTrue(ReflectionHelpers.getField<Boolean>(pane(), "mHasRemoteUpdateDuringHistory"))

        trashWhileOnScreen(SECOND_KEY)
        waitUntil("the pane leaves the trashed note") { paneKey() != SECOND_KEY }
        settle()
        runAutosave()

        assertEquals(THIRD_KEY, paneKey())
        assertEquals(true, storedMarkdown(SECOND_KEY))
        assertEquals(modifiedBefore, storedModification(SECOND_KEY))
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
    }

    @Test
    fun copyingALinkAfterThePaneLostItsLastNoteDoesNotCrash() {
        openNotes()
        trashInBucket(SECOND_KEY)
        trashInBucket(THIRD_KEY)
        waitUntil("the list keeps only the open note") { listKeys() == listOf(FIRST_KEY) }
        settle()

        trashWhileOnScreen(FIRST_KEY)
        waitUntil("the pane shows the placeholder") { pane().isPlaceholderVisible() }
        settle()
        // The overflow menu was already open, so it still offers the old note's items.
        controller.get().onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, menuItem(R.id.menu_copy_internal))
        controller.get().onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, menuItem(R.id.menu_copy))
        idle()

        assertTrue(pane().isPlaceholderVisible())
        assertEquals(emptyList<String>(), snackbarTexts())
    }

    @Test
    fun publishingAfterThePaneLostItsLastNoteShowsNoSnackbar() {
        openNotes()
        goOnline()
        trashInBucket(SECOND_KEY)
        trashInBucket(THIRD_KEY)
        waitUntil("the list keeps only the open note") { listKeys() == listOf(FIRST_KEY) }
        settle()

        trashWhileOnScreen(FIRST_KEY)
        waitUntil("the pane shows the placeholder") { pane().isPlaceholderVisible() }
        settle()
        // The overflow menu was already open, so it still offers Publish.
        controller.get().onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, menuItem(R.id.menu_publish))
        idle()

        assertEquals(null, ReflectionHelpers.getField<Any?>(pane(), "mPublishingSnackbar"))
        assertEquals(emptyList<String>(), snackbarTexts())
        assertFalse(isMarkedForPublishing(FIRST_KEY))
    }

    @Test
    fun aPublishThatFinishesAfterThePaneMovedLeavesTheNewNoteOpen() {
        openNotes()
        selectInList(SECOND_KEY)
        goOnline()
        val repository = holdPaneRepository()
        controller.get().onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, menuItem(R.id.menu_publish))
        idle()

        trashWhileOnScreen(SECOND_KEY)
        waitUntil("the pane leaves the trashed note") { paneKey() != SECOND_KEY }
        settle()
        assertEquals(THIRD_KEY, paneKey())
        // The slow publish of the note the pane left finishes now, and then the editor saves.
        repository.publish.complete(Unit)
        waitUntil("the publish is stored") { isMarkedForPublishing(SECOND_KEY) }
        settle()
        runAutosave()

        assertEquals(THIRD_KEY, paneKey())
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
        assertEquals(THIRD_CONTENT, storedContent(THIRD_KEY))
    }

    @Test
    fun aNoteOpenedWhileTheTrashEmptiesStaysInThePane() {
        trashInBucket(SECOND_KEY)
        trashInBucket(THIRD_KEY)
        openNotes()
        val repository = holdActivityRepository()
        selectTrashInDrawer(trashedNotes = 2)
        selectInList(SECOND_KEY)

        emptyTrashFromMenu()
        settle()
        assertTrue(pane().isPlaceholderVisible())
        // While the purge runs, the user goes back to All Notes, which opens its first note.
        selectAllNotesInDrawer()
        waitUntil("the pane shows the first note") { paneKey() == FIRST_KEY && activatedKey() == FIRST_KEY }
        settle()
        repository.emptyTrash.complete(Unit)
        waitUntil("the trash is empty") { application.mBuckets.notes.count() == 1 }
        settle()

        assertEquals(FIRST_KEY, paneKey())
        assertEquals(FIRST_CONTENT, paneText())
        assertFalse(pane().isPlaceholderVisible())
        assertEquals(FIRST_KEY, activatedKey())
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
    fun theNewNoteForANoteDeletedWhileTypingKeepsItsTagsButNotItsCollaborators() {
        val note: Note = application.mBuckets.notes.get(FIRST_KEY)
        note.tags = listOf("work", "friend@example.com")
        note.save()
        waitUntil("the tags are stored") { storedTags(FIRST_KEY) == listOf("work", "friend@example.com") }
        settle()
        openNotes()
        typeInPane(TYPED_CONTENT)

        deleteWhileOnScreen(FIRST_KEY)
        waitUntil("the typing is saved as a new note") { storedNoteKeyWithContent(TYPED_CONTENT) != null }

        assertEquals(listOf("work"), storedTags(storedNoteKeyWithContent(TYPED_CONTENT)!!))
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

    @Test
    fun tappingTheSearchIconOpensSearch() {
        openNotes()
        // A late report of the open note's save rebuilds the menu, which closes an empty search.
        settle()

        val tapped = searchItem()
        // Through the icon itself: expanding the item in code skips its click listener.
        controller.get().findViewById<View>(R.id.toolbar).findViewById<View>(R.id.menu_search).performClick()
        settle()

        assertEquals(true, searchItem().isActionViewExpanded)
        // Not merely opened again after a rebuild closed it.
        assertSame(tapped, searchItem())
        assertEquals(true, pane().isPlaceholderVisible())
    }

    @Test
    fun aNoteTrashedElsewhereDuringAnEmptySearchKeepsSearchOpen() {
        openNotes()
        // Opening a note rebuilds the menu a little later, which closes a search without an open result.
        settle()
        searchItem().expandActionView()
        settle()
        trashWhileOnScreen(SECOND_KEY)
        settle()

        assertEquals(true, searchItem().isActionViewExpanded)
    }

    @Test
    fun theOpenNoteTrashedElsewhereDuringASearchKeepsSearchOpen() {
        openNotes()
        // Opening a note rebuilds the menu a little later, which closes a search without an open result.
        settle()
        searchItem().expandActionView()
        ReflectionHelpers.getField<SearchView>(controller.get(), "mSearchView").setQuery("note", true)
        settle()
        selectInList(SECOND_KEY)
        settle()
        assertEquals(true, searchItem().isActionViewExpanded)
        trashWhileOnScreen(SECOND_KEY)
        settle()

        assertEquals(true, searchItem().isActionViewExpanded)
    }

    private fun searchItem(): MenuItem = ReflectionHelpers.getField(controller.get(), "mSearchMenuItem")

    private fun openNotes(firstKey: String? = FIRST_KEY) {
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        if (firstKey == null) {
            waitUntil("the pane shows the placeholder") { pane().isPlaceholderVisible() }
            return
        }

        waitUntil("the pane shows the first note") { paneKey() == firstKey && paneText() == FIRST_CONTENT }
        waitUntil("the list activates the first note") { activatedKey() == firstKey }
    }

    // Trashes or restores here, and brings the list without the note before the write reports back, as a slow read
    // of the note that follows the write leaves them.
    private fun trashHereWithTheListFirst(key: String, trashed: Boolean = true, meanwhile: () -> Unit = {}) {
        val repository = holdActivityRepository()
        controller.get().trashNote(key, trashed)
        waitUntil("$key is stored") {
            runCatching { application.mBuckets.notes.get(key).isDeleted == trashed }.getOrDefault(false)
        }
        controller.get().onNotesChanged()
        waitUntil("the list drops $key") { key !in listKeys() }
        settle()
        meanwhile()
        repository.trashReported.complete(Unit)
        settle()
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
        // The tags stream's first emission then asks for the same list, which isn't read again.
        waitUntil("the list refreshed for the resume") { refreshSequence() > refreshesBefore }
        settle()
    }

    // Two older revisions of the pane's note, with the slider on the oldest, as the history sheet shows them.
    private fun previewOlderRevisionOfThePaneNote(key: String): HistoryBottomSheetDialog {
        val pane = pane()
        val sheet = HistoryBottomSheetDialog()
        sheet.show(pane.parentFragmentManager, ReflectionHelpers.getField<Note>(pane, "mNote"))
        val revisions = listOf(OLDER_REVISION, NEWER_REVISION).map { content ->
            Note(key).apply {
                this.content = content
                modificationDate = Calendar.getInstance()
            }
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(revisions))
        HistorySheetRobot(sheet).moveTo(0)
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

    private fun selectTrashInDrawer(trashedNotes: Int = 3) {
        controller.get().findViewById<NavigationView>(R.id.navigation_view).menu
            .performIdentifierAction(TagsAdapter.TRASH_ID, 0)
        waitUntil("the list shows the trash") { activatedKey() != null && listKeys().size == trashedNotes }
        settle()
    }

    private fun selectAllNotesInDrawer() {
        controller.get().findViewById<NavigationView>(R.id.navigation_view).menu
            .performIdentifierAction(TagsAdapter.ALL_NOTES_ID, 0)
    }

    private fun menuItem(id: Int): MenuItem = mock { on { itemId } doReturn id }

    // The texts of the snackbars on screen.
    private fun snackbarTexts(): List<String> = viewsWithId(com.google.android.material.R.id.snackbar_text)
        .map { (it as TextView).text.toString() }

    // NotesActivity's own streams, e.g. Empty Trash, from now on go through the returned repository.
    private fun holdActivityRepository(): HeldRepository {
        val streams: NotesActivityStreams = ReflectionHelpers.getField(controller.get(), "mNotesActivityStreams")
        val repository = HeldRepository(ReflectionHelpers.getField(streams, "notesRepository"))
        ReflectionHelpers.setField(streams, "notesRepository", repository)
        heldRepository = repository
        return repository
    }

    // The pane's own writes, e.g. a publish, from now on go through the returned repository.
    private fun holdPaneRepository(): HeldRepository {
        val pane = pane()
        val streams: NoteEditorStreams = ReflectionHelpers.getField(pane, "mNoteEditorStreams")
        val repository = HeldRepository(ReflectionHelpers.getField(streams, "notesRepository"))
        ReflectionHelpers.setField(pane, "mNoteEditorStreams", NoteEditorStreams(repository, pane.lifecycleScope))
        heldRepository = repository
        return repository
    }

    private fun storedMarkdown(key: String): Boolean? =
        runCatching { application.mBuckets.notes.get(key).isMarkdownEnabled }.getOrNull()

    private fun storedModification(key: String): Long? =
        runCatching { application.mBuckets.notes.get(key).modificationDate.timeInMillis }.getOrNull()

    // What the Empty Trash menu item and its confirmation do.
    private fun emptyTrashFromMenu() {
        assertTrue(controller.get().onOptionsItemSelected(menuItem(R.id.menu_empty_trash)))
        idle()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
    }

    // From now on the notes bucket stores and removes nothing until the test runs its held work.
    private fun holdNotesStore(): HeldStore {
        val bucket = application.mBuckets.notes
        val store = HeldStore(ReflectionHelpers.getField(bucket, "mExecutor"))
        ReflectionHelpers.setField(bucket, "mExecutor", store)
        heldStore = store
        return store
    }

    // The actions of the snackbars on screen, e.g. Undo after a publish or Retry after a failed one.
    private fun snackbarActions(): List<View> = viewsWithId(com.google.android.material.R.id.snackbar_action)

    private fun viewsWithId(id: Int): List<View> {
        val views = ArrayList<View>()
        val pending = ArrayDeque<View>()
        pending.add(controller.get().window.decorView)
        while (pending.isNotEmpty()) {
            val view = pending.removeFirst()
            if (view.id == id && view.visibility == View.VISIBLE) {
                views.add(view)
            }
            if (view is ViewGroup) {
                (0 until view.childCount).forEach { pending.add(view.getChildAt(it)) }
            }
        }
        return views
    }

    private fun currentNoteOfTheActivity(): Note? = ReflectionHelpers.getField(controller.get(), "mCurrentNote")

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
    private fun settle() = RobolectricTestSync.settle(SETTLE_TIME)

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

    /**
     * The notes repository with its Empty Trash and publish held until the test lets them run, as a slow purge or
     * a slow network leaves them.
     */
    private class HeldRepository(private val real: NotesRepository) : NotesRepository by real {
        val emptyTrash = CompletableDeferred<Unit>()
        val publish = CompletableDeferred<Unit>()
        val trashReported = CompletableDeferred<Unit>()

        override suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note> {
            val notes = real.setTrashed(keys, trashed)
            trashReported.await()
            return notes
        }

        override suspend fun emptyTrash() {
            emptyTrash.await()
            real.emptyTrash()
        }

        override suspend fun setPublished(key: String, published: Boolean): Note? {
            publish.await()
            return real.setPublished(key, published)
        }

        fun releaseAll() {
            emptyTrash.complete(Unit)
            publish.complete(Unit)
            trashReported.complete(Unit)
        }
    }

    /**
     * Holds the notes bucket's background work, removals included, so the test can run it one task at a time,
     * as Simperium's executor works through a purge while the list refreshes.
     */
    private class HeldStore(val original: Executor) : Executor {
        private val held = ArrayList<Runnable>()
        private var isHolding = true

        override fun execute(task: Runnable) {
            val isHeld = synchronized(held) {
                if (isHolding) {
                    held.add(task)
                }
                isHolding
            }

            if (!isHeld) {
                original.execute(task)
            }
        }

        fun heldCount(): Int = synchronized(held) { held.size }

        // Runs the oldest held task on the calling thread. False when none is held.
        fun runNext(): Boolean {
            val task = synchronized(held) { held.removeFirstOrNull() } ?: return false
            task.run()
            return true
        }

        // Runs what is still held, then hands new work to the executor again.
        fun release() {
            val tasks = synchronized(held) {
                isHolding = false
                held.toList().also { held.clear() }
            }
            tasks.forEach { it.run() }
        }
    }

    companion object {
        private val SETTLE_TIME = Duration.ofMillis(12_500)
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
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
        private const val REMOTE_CONTENT = "First note, edited on another device"
        private const val MAX_PURGE_STEPS = 50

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
