package com.automattic.simplenote

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.text.TextWatcher
import android.text.style.URLSpan
import android.view.ActionMode
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.SeekBar
import androidx.appcompat.widget.SearchView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.google.android.material.navigation.NavigationView
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.DefaultAppLock
import org.wordpress.passcodelock.PasscodeUnlockActivity
import java.time.Duration
import java.util.Calendar

/**
 * A large screen in landscape shows the note list and the editor pane side by side. A fresh NotesActivity opens
 * the first note of the list in the pane. Coming back to it (Home and back, or another activity closing) or
 * recreating it must keep the note the user opened instead: the navigation tags stream emits again on every
 * resume, and when that emission selected the first note, the pane switched notes under an open history sheet,
 * whose Restore then wrote the other note's old revision into the first note. The production Simplenote
 * application runs, because the editor loads its notes from the application's notes bucket. Robolectric's Bouncy
 * Castle refuses version 1 BKS key stores unless told otherwise, and the Simperium client loads one for its
 * pinned certificates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletResumeSelectionTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>
    private var previousLock: AbstractAppLock? = null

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
        // The bucket tells its save listeners after storing. A late save event would reach the activity's note
        // stream and refresh the list again, cancelling the first-note selection of a fresh start.
        settle()
    }

    @After
    fun closeNotes() {
        runCatching { controller.pause().stop().destroy() }
        previousLock?.let { AppLockManager.getInstance().setCurrentAppLock(it) }
    }

    @Test
    fun aFreshStartOpensTheFirstNoteInThePane() {
        openNotes()

        assertEquals(listOf(FIRST_KEY, SECOND_KEY, THIRD_KEY), listKeys())
        assertEquals(FIRST_KEY, activatedKey())
        assertEquals(FIRST_KEY, paneKey())
        assertEquals(FIRST_CONTENT, paneText())
    }

    // The first note's read can end after the shared note's, and the pane then shows the first note.
    @Test
    fun aShareThatStartsTheAppOpensInThePane() {
        val shareIsStored = CompletableDeferred<Unit>()
        val firstLoad = CompletableDeferred<Unit>()
        startWithShare(shareIsStored, mapOf(FIRST_KEY to firstLoad))
        waitUntil("the list is read") { listKeys().size == 3 }
        settle()

        shareIsStored.complete(Unit)
        waitForThePaneAndTheList(SHARED)
        firstLoad.complete(Unit)
        settle()

        assertThePaneShows(SHARED)
    }

    @Test
    fun aShareOverAnOpenNoteListOpensInThePane() {
        openNotes()
        val firstController = controller
        firstController.pause()
        val shareIsStored = CompletableDeferred<Unit>()
        val firstLoad = CompletableDeferred<Unit>()

        startWithShare(shareIsStored, mapOf(FIRST_KEY to firstLoad))
        waitUntil("the list is read") { listKeys().size == 3 }
        settle()
        shareIsStored.complete(Unit)
        waitForThePaneAndTheList(SHARED)
        firstLoad.complete(Unit)
        settle()

        assertThePaneShows(SHARED)
        firstController.stop().destroy()
    }

    // E.g. the screen went off, or the passcode screen came up, before the note was stored.
    @Test
    fun aShareStoredWhileTheScreenIsPausedOpensInThePaneOnReturn() {
        val shareIsStored = CompletableDeferred<Unit>()
        val firstLoad = CompletableDeferred<Unit>()
        startWithShare(shareIsStored, mapOf(FIRST_KEY to firstLoad))
        controller.pause()
        waitUntil("the list is read") { listKeys().size == 3 }
        settle()

        shareIsStored.complete(Unit)
        settle()
        firstLoad.complete(Unit)
        settle()
        controller.resume()
        settle()

        assertThePaneShows(SHARED)
    }

    @Test
    fun aShareThroughANewIntentReplacesThePaneNote() {
        openNotes()
        selectInList(SECOND_KEY)

        controller.pause()
        controller.newIntent(shareIntent())
        controller.resume()
        waitForThePaneAndTheList(SHARED)
        settle()

        assertThePaneShows(SHARED)
    }

    @Test
    fun aNoteOpenedWhileTheShareIsBeingStoredStaysInThePane() {
        val shareIsStored = CompletableDeferred<Unit>()
        startWithShare(shareIsStored)
        waitUntil("the list is read") { listKeys().size == 3 }
        settle()
        selectInList(SECOND_KEY)

        shareIsStored.complete(Unit)
        waitUntil("the shared note is listed") { listKeys().size == 4 }
        settle()

        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_KEY, activatedKey())
        assertEquals(SECOND_CONTENT, paneText())
    }

    @Test
    fun aShareIsNotReplacedByTheFirstNoteOfAListPickedBeforeIt() {
        val shareIsStored = CompletableDeferred<Unit>()
        startWithShare(shareIsStored, intent = Intent(application, NotesActivity::class.java))
        waitUntil("the pane shows the first note") { paneText() == FIRST_CONTENT }
        settle()

        // As a drawer pick does, with the share arriving before the picked list.
        noteListFragment().refreshListFromNavSelect()
        controller.newIntent(shareIntent())
        settle()
        shareIsStored.complete(Unit)
        waitUntil("the shared note is listed") { listKeys().size == 4 }
        settle()

        assertThePaneShows(SHARED)
    }

    @Test
    fun aShareStoredWhilePausedOpensEvenIfATappedNoteIsReadAfterIt() {
        openNotes()
        val secondLoad = CompletableDeferred<Unit>()
        holdPaneLoads(mapOf(SECOND_KEY to secondLoad))
        tapInList(SECOND_KEY)
        controller.pause()
        controller.newIntent(shareIntent())
        settle()

        secondLoad.complete(Unit)
        settle()
        controller.resume()
        waitForThePaneAndTheList(SHARED)
        settle()

        assertThePaneShows(SHARED)
    }

    @Test
    fun aShareThatCannotBeStoredLeavesTheFirstNoteToOpen() {
        val shareIsStored = CompletableDeferred<Unit>()
        startWithShare(shareIsStored)
        waitUntil("the list is read") { listKeys().size == 3 }
        settle()

        shareIsStored.completeExceptionally(IllegalStateException("The store is full"))

        waitUntil("the pane shows the first note") { paneKey() == FIRST_KEY && activatedKey() == FIRST_KEY }
    }

    @Test
    fun anEarlierTapThatIsReadLastDoesNotReplaceTheLaterOne() {
        openNotes()
        val secondLoad = CompletableDeferred<Unit>()
        holdPaneLoads(mapOf(SECOND_KEY to secondLoad))
        tapInList(SECOND_KEY)
        tapInList(THIRD_KEY)
        waitUntil("the pane shows the third note") { paneKey() == THIRD_KEY && paneText() == THIRD_CONTENT }

        secondLoad.complete(Unit)
        settle()

        assertThePaneShows(THIRD_CONTENT)
        assertEquals(1, paneWatchers())
    }

    @Test
    fun aFirstNoteThatIsReadLateDoesNotReplaceATappedNote() {
        val firstLoad = CompletableDeferred<Unit>()
        controller = Robolectric.buildActivity(NotesActivity::class.java)
        holdPaneLoadsFromTheStart(mapOf(FIRST_KEY to firstLoad))
        controller.setup()
        waitUntil("the list is read") { listKeys().size == 3 }
        settle()
        tapInList(SECOND_KEY)
        waitUntil("the pane shows the second note") { paneText() == SECOND_CONTENT }

        firstLoad.complete(Unit)
        settle()

        assertThePaneShows(SECOND_CONTENT)
    }

    // No newer read cancels this one: it checks for itself that the pane still shows its note.
    @Test
    fun theReadOnReturnThatEndsLastDoesNotReplaceATappedNote() {
        openNotes()
        val readOnReturn = CompletableDeferred<Unit>()
        holdPaneLoads(mapOf(FIRST_KEY to readOnReturn))
        controller.pause()
        val changed = application.mBuckets.notes.get(FIRST_KEY)
        changed.content = FIRST_CONTENT + TYPED
        changed.save()
        waitUntil("the change is stored") { storedContent(FIRST_KEY) == FIRST_CONTENT + TYPED }
        controller.resume()
        idle()
        tapInList(SECOND_KEY)
        waitUntil("the pane shows the second note") { paneText() == SECOND_CONTENT }

        readOnReturn.complete(Unit)
        settle()

        assertThePaneShows(SECOND_CONTENT)
    }

    @Test
    fun typingRightAfterASecondTapStaysInTheSecondNoteTapped() {
        openNotes()
        val secondLoad = CompletableDeferred<Unit>()
        holdPaneLoads(mapOf(SECOND_KEY to secondLoad))
        tapInList(SECOND_KEY)
        tapInList(THIRD_KEY)
        waitUntil("the pane shows the third note") { paneKey() == THIRD_KEY && paneText() == THIRD_CONTENT }
        typeInPane(TYPED)

        secondLoad.complete(Unit)

        assertEquals(THIRD_CONTENT + TYPED, settledStoredContent(THIRD_KEY))
        assertEquals(THIRD_CONTENT + TYPED, paneText())
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
    }

    @Test
    fun typingWhileTheNextNoteIsReadIsSavedToTheNoteBeingLeft() {
        openNotes()
        val secondLoad = CompletableDeferred<Unit>()
        holdPaneLoads(mapOf(SECOND_KEY to secondLoad))
        tapInList(SECOND_KEY)
        typeInPane(TYPED)

        tapInList(THIRD_KEY)
        waitUntil("the pane shows the third note") { paneKey() == THIRD_KEY && paneText() == THIRD_CONTENT }
        secondLoad.complete(Unit)

        assertEquals(FIRST_CONTENT + TYPED, settledStoredContent(FIRST_KEY))
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
        assertEquals(THIRD_CONTENT, storedContent(THIRD_KEY))
        assertEquals(THIRD_CONTENT, paneText())
    }

    @Test
    fun typingWhileTheNextNoteIsReadIsSavedWhenTheScreenIsLeft() {
        openNotes()
        holdPaneLoads(mapOf(SECOND_KEY to CompletableDeferred()))
        tapInList(SECOND_KEY)
        typeInPane(TYPED)

        controller.pause().stop()

        assertEquals(FIRST_CONTENT + TYPED, settledStoredContent(FIRST_KEY))
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
    }

    @Test
    fun aPaneClearedWhileANoteIsReadStaysEmpty() {
        openNotes()
        val secondLoad = CompletableDeferred<Unit>()
        holdPaneLoads(mapOf(SECOND_KEY to secondLoad))
        tapInList(SECOND_KEY)
        typeInPane(TYPED)

        controller.get().showDetailPlaceholder()
        secondLoad.complete(Unit)
        settle()

        assertEquals(true, pane().isPlaceholderVisible())
        assertEquals(null, paneKey())
        assertEquals("", paneText())
        assertEquals(false, ReflectionHelpers.getField<Boolean>(pane(), "mIsLoadingNote"))
        assertEquals(null, ReflectionHelpers.getField<String?>(pane(), "mReadingNoteKey"))
        assertEquals(1, paneWatchers())
        assertEquals(FIRST_CONTENT + TYPED, storedContent(FIRST_KEY))
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
    }

    @Test
    fun aRebuiltPanesCursorDoesNotGoToANoteTappedWhileItIsRead() {
        openNotes()
        selectInList(SECOND_KEY)
        ReflectionHelpers.getField<EditText>(pane(), "mContentEditText").setSelection(5)
        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()
        settle()
        controller = Robolectric.buildActivity(NotesActivity::class.java)
        holdPaneLoadsFromTheStart(mapOf(SECOND_KEY to CompletableDeferred()))
        controller.create(savedState).start().restoreInstanceState(savedState).postCreate(savedState).resume().visible()
        waitUntil("the list is read") { listKeys().size == 3 }
        settle()

        tapInList(THIRD_KEY)
        waitUntil("the pane shows the third note") { paneText() == THIRD_CONTENT }

        // Not the 5 saved for the second note.
        assertEquals(0, paneCursor())
    }

    @Test
    fun aLinkedNoteThatIsReadLateDoesNotReplaceANewNote() {
        openNotes()
        val linkedRead = openHeldLink(SECOND_KEY)
        noteListFragment().addNote(TYPED)
        settle()

        linkedRead.complete(Unit)
        settle()

        assertThePaneShows(TYPED)
    }

    @Test
    fun aLinkedNoteThatIsReadLateDoesNotReplaceASharedNote() {
        openNotes()
        val linkedRead = openHeldLink(SECOND_KEY)
        controller.newIntent(shareIntent())
        waitForThePaneAndTheList(SHARED)

        linkedRead.complete(Unit)
        settle()

        assertThePaneShows(SHARED)
    }

    @Test
    fun aLinkedNoteStillOpensAfterTheListPicksANoteByItself() {
        openNotes()
        selectInList(SECOND_KEY)
        val linkedRead = openHeldLink(THIRD_KEY)
        noteListFragment().refreshListFromNavSelect()
        waitUntil("the list's first note is picked") { paneText() == FIRST_CONTENT }

        linkedRead.complete(Unit)
        waitUntil("the pane shows the linked note") { paneText() == THIRD_CONTENT }
        settle()

        assertThePaneShows(THIRD_CONTENT)
    }

    @Test
    fun typingWhileANoteIsReadStaysWhenTheNoteBeingLeftIsAskedForAgain() {
        openNotes()
        val secondLoad = CompletableDeferred<Unit>()
        holdPaneLoads(mapOf(SECOND_KEY to secondLoad))
        tapInList(SECOND_KEY)
        typeInPane(TYPED)

        tapInList(FIRST_KEY)
        settle()
        secondLoad.complete(Unit)

        assertEquals(FIRST_CONTENT + TYPED, settledStoredContent(FIRST_KEY))
        assertEquals(FIRST_CONTENT + TYPED, paneText())
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
    }

    @Test
    fun aLinkedNoteThatIsReadLateDoesNotReplaceATappedNote() {
        openNotes()
        val linkedRead = openHeldLink(SECOND_KEY)
        tapInList(THIRD_KEY)
        waitUntil("the pane shows the third note") { paneText() == THIRD_CONTENT }

        linkedRead.complete(Unit)
        settle()

        assertThePaneShows(THIRD_CONTENT)
    }

    // E.g. a fold that opens and shuts again faster than the note is read.
    @Test
    fun aPaneRebuiltAgainBeforeItsNoteIsReadStillOpensIt() {
        openNotes()
        selectInList(SECOND_KEY)
        reopenAfterProcessDeath("+land", heldPaneLoads = mapOf(SECOND_KEY to CompletableDeferred()))

        reopenAfterProcessDeath("+land")

        assertThePaneShows(SECOND_CONTENT)
    }

    @Test
    fun aRebuiltPaneOpensTheNoteThatWasBeingReadInsteadOfTheOneShown() {
        openNotes()
        holdPaneLoads(mapOf(SECOND_KEY to CompletableDeferred()))
        tapInList(SECOND_KEY)

        reopenAfterProcessDeath("+land")

        assertThePaneShows(SECOND_CONTENT)
    }

    @Test
    fun aLinkedNoteStillOpensWithItsCursorAfterARebuildBeforeItWasRead() {
        val typing = Bundle()
        val position = NoteEditorTypingState.Position(SECOND_CONTENT, 5)
        NoteEditorTypingState(SECOND_KEY, true, false, position, position).writeTo(typing)
        val intent = Intent(application, NotesActivity::class.java)
            .putExtra(NotesActivity.KEY_OPEN_NOTE_ID, SECOND_KEY)
            .putExtra(NoteEditorFragment.ARG_TYPING_STATE, typing)
        controller = Robolectric.buildActivity(NotesActivity::class.java, intent)
        whileLinkReadsAreHeld(CompletableDeferred()) { controller.setup() }
        waitUntil("the list is read") { listKeys().size == 3 }
        settle()

        reopenAfterProcessDeath("+land")

        assertThePaneShows(SECOND_CONTENT)
        assertEquals(5, paneCursor())
    }

    @Test
    fun theNoteOfAPaneRebuiltAsOnePaneStillOpensAfterAnotherRebuild() {
        openNotes()
        selectInList(SECOND_KEY)
        val content = ReflectionHelpers.getField<EditText>(pane(), "mContentEditText")
        content.requestFocus()
        content.setSelection(5)
        whileLinkReadsAreHeld(CompletableDeferred()) { reopenAfterProcessDeath(ONE_PANE) }

        reopenAfterProcessDeath(ONE_PANE)

        val opened = shadowOf(controller.get()).nextStartedActivity
        assertEquals(SECOND_KEY, opened?.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        assertNotNull(opened?.getBundleExtra(NoteEditorFragment.ARG_TYPING_STATE))
    }

    @Test
    fun theNoteOfAPaneRebuiltAsOnePaneIsNotOpenedAgainByAnotherRebuild() {
        openNotes()
        selectInList(SECOND_KEY)
        reopenAfterProcessDeath(ONE_PANE)
        assertNotNull(shadowOf(controller.get()).nextStartedActivity)

        reopenAfterProcessDeath(ONE_PANE)

        assertEquals(null, shadowOf(controller.get()).nextStartedActivity)
    }

    @Test
    fun aSharedNoteWaitingWhenTheWindowLosesThePaneIsOpenedOnce() {
        startWithShareStoredWhilePaused()

        resizeWithoutResume(ONE_PANE)
        controller.resume()
        settle()

        assertEquals(1, openedNotes().size)
    }

    @Test
    fun aSharedNoteWaitingWhenTheWindowGetsASecondPaneStillAsksForThePasscode() {
        val lock = PasscodeLock()
        usePasscode(lock)
        RuntimeEnvironment.setQualifiers(ONE_PANE)
        startWithShareStoredWhilePaused()

        resizeWithoutResume("large-land")
        controller.resume()
        settle()

        val unlockScreen = PasscodeUnlockActivity::class.java.name
        assertEquals(listOf(unlockScreen), startedActivities().map { it.component?.className })
        assertEquals(emptyList<String>(), lock.getExemptActivities().toList())
        assertEquals(SHARED, paneText())
    }

    @Test
    fun aPaneThatGoesWhileItReadsANoteLeavesThatNoteOpen() {
        openNotes()
        holdPaneLoads(mapOf(SECOND_KEY to CompletableDeferred()))
        tapInList(SECOND_KEY)

        resizeWithoutResume(ONE_PANE)
        settle()

        assertEquals(listOf(SECOND_KEY), openedNotes())
    }

    @Test
    fun aNarrowRebuildWhileThePaneReadsANoteOpensThatNote() {
        openNotes()
        holdPaneLoads(mapOf(SECOND_KEY to CompletableDeferred()))
        tapInList(SECOND_KEY)

        reopenAfterProcessDeath(ONE_PANE)

        assertEquals(listOf(SECOND_KEY), openedNotes())
    }

    @Test
    fun aNoteWaitingToOpenInOnePaneOpensInThePaneAfterAWideRebuild() {
        openNotes()
        selectInList(SECOND_KEY)
        whileLinkReadsAreHeld(CompletableDeferred()) { reopenAfterProcessDeath(ONE_PANE) }

        reopenAfterProcessDeath("large-land")

        assertThePaneShows(SECOND_CONTENT)
    }

    @Test
    fun theNoteLeftInThePaneDoesNotOpenAfterALinkedNoteIsClosed() {
        openNotes()
        selectInList(SECOND_KEY)
        val lock = PasscodeLock().apply { isPending = true }
        usePasscode(lock)
        reopenAfterProcessDeath(ONE_PANE) { it.putString("STATE_LINKED_NOTE_ID", THIRD_KEY) }
        assertEquals(listOf(THIRD_KEY), openedNotes())

        lock.isPending = false
        controller.pause().resume()
        settle()

        assertEquals(emptyList<String?>(), openedNotes())
    }

    // The list's first note is another one with pinned notes, as here, or with another sort order.
    @Test
    fun aSharedNoteStillOpensAfterARebuildBehindTheUnlockScreen() {
        pinTheFirstNote()
        startWithShareStoredWhilePaused()

        reopenAfterProcessDeath("large-land", noteCount = 4)

        assertThePaneShows(SHARED)
    }

    @Test
    fun aSharedNoteWaitingThroughARebuildIsOpenedOnceWhenTheWindowLosesThePane() {
        openNotes()
        val lock = PasscodeLock()
        usePasscode(lock)
        controller.pause()
        controller.newIntent(shareIntent())
        settle()
        lock.isPending = true
        reopenAfterProcessDeath("large-land", noteCount = 4)

        controller.pause()
        resizeWithoutResume(ONE_PANE)
        lock.isPending = false
        controller.resume()
        settle()

        assertEquals(listOf(SHARED), openedNotes().map { storedContent(it!!) })
    }

    @Test
    fun theListDoesNotPickItsFirstNoteWhileASharedNoteWaitsForTheUnlock() {
        val lock = PasscodeLock()
        usePasscode(lock)
        startWithShareStoredWhilePaused()
        lock.isPending = true

        reopenAfterProcessDeath("large-land", noteCount = 4)

        assertEquals(true, pane().isPlaceholderVisible())
    }

    @Test
    fun aSharedNoteStillOpensAfterTwoRebuildsBehindTheUnlockScreen() {
        pinTheFirstNote()
        val lock = PasscodeLock()
        usePasscode(lock)
        startWithShareStoredWhilePaused()
        lock.isPending = true
        reopenAfterProcessDeath("large-land", noteCount = 4)
        reopenAfterProcessDeath("large-land", noteCount = 4)

        lock.isPending = false
        controller.pause().resume()
        settle()

        assertThePaneShows(SHARED)
    }

    @Test
    fun aNoteWaitingForTheUnlockDoesNotOpenAfterAnotherIsTapped() {
        openNotes()
        selectInList(SECOND_KEY)
        val lock = PasscodeLock().apply { isPending = true }
        usePasscode(lock)
        reopenAfterProcessDeath(ONE_PANE)
        tapInList(THIRD_KEY)
        assertEquals(listOf(THIRD_KEY), openedNotes())

        lock.isPending = false
        controller.pause().resume()
        settle()

        assertEquals(emptyList<String?>(), openedNotes())
    }

    @Test
    fun returningToNotesKeepsTheSelectedNoteInThePane() {
        openNotes()
        selectInList(SECOND_KEY)

        returnFromHome()

        assertEquals(SECOND_KEY, activatedKey())
        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_CONTENT, paneText())
        assertEquals(FIRST_CONTENT, settledStoredContent(FIRST_KEY))
    }

    @Test
    fun recreatingNotesKeepsTheRestoredNoteInThePane() {
        openNotes()
        selectInList(SECOND_KEY)

        controller.recreate()
        waitUntil("the recreated pane loads a note") { paneKey() != null }
        settle()

        assertEquals(SECOND_KEY, activatedKey())
        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_CONTENT, paneText())
    }

    @Test
    fun aLinkedNoteOpensInThePaneInsteadOfTheFirstOne() {
        openLinkedNote(SECOND_KEY)

        settle()
        assertEquals(SECOND_KEY, paneKey())
        assertEquals(SECOND_KEY, activatedKey())
    }

    @Test
    fun aLinkThatReachesTheOpenNoteListOpensInThePane() {
        openNotes()

        controller.pause()
        controller.newIntent(linkIntent(THIRD_KEY))
        controller.resume()

        waitUntil("the pane shows the linked note") { paneKey() == THIRD_KEY && activatedKey() == THIRD_KEY }
    }

    // An editor above the note list asks for this when the tablet turns to two panes.
    @Test
    fun aNoteBackFromAnEditorOpensInThePaneWithTheTagStillSelected() {
        openNotes()
        selectNewTag()

        controller.pause()
        controller.newIntent(linkIntent(THIRD_KEY).putExtra(NotesActivity.KEY_KEEP_NOTE_LIST, true))
        controller.resume()

        waitUntil("the pane shows the linked note") { paneKey() == THIRD_KEY }
        settle()
        assertEquals(TAG_NAME, selectedTagName())
    }

    // Once the process is killed, the system restores the activity with the intent it was first started with.
    @Test
    fun restoringNotesAfterProcessDeathDoesNotOpenAnOldLinkAgain() {
        openLinkedNote(SECOND_KEY)
        selectInList(THIRD_KEY)
        val savedState = Bundle()
        controller.pause()
        idle()
        controller.saveInstanceState(savedState).stop().destroy()
        settle()

        controller = Robolectric.buildActivity(NotesActivity::class.java, linkIntent(SECOND_KEY)).setup(savedState)
        waitUntil("the restored pane loads a note") { paneKey() != null }
        settle()

        assertEquals(THIRD_KEY, paneKey())
        assertEquals(THIRD_KEY, activatedKey())
    }

    @Test
    fun recreatingNotesKeepsTheHistorySheetAtTheSelectedRevision() {
        openNotes()
        selectInList(SECOND_KEY)
        previewOlderRevisionOfThePaneNote()

        controller.recreate()
        waitUntil("the recreated pane shows the revision") { paneKey() == SECOND_KEY && paneText() == OLDER_REVISION }
        settle()

        val sheet = openSheet<HistoryBottomSheetDialog>(HistoryBottomSheetDialog.TAG)
        assertEquals(true, sheet?.requireDialog()?.isShowing)
        assertEquals(OLDER_REVISION, paneText())
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))

        sheet!!.requireDialog().findViewById<View>(R.id.cancel_history_button).performClick()
        settle()

        assertEquals(null, openSheet<HistoryBottomSheetDialog>(HistoryBottomSheetDialog.TAG))
        assertEquals(SECOND_CONTENT, paneText())
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
    }

    @Test
    fun openingThePaneNoteAgainKeepsTheHistoryPreview() {
        openNotes()
        selectInList(SECOND_KEY)
        val sheet = previewOlderRevisionOfThePaneNote()

        // The list can open the note the pane already shows, e.g. when it selects its first note late.
        pane().setNote(SECOND_KEY)
        settle()

        assertEquals(true, sheet.requireDialog().isShowing)
        assertEquals(0, sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress)
        assertEquals(OLDER_REVISION, paneText())
        assertEquals(SECOND_CONTENT, settledStoredContent(SECOND_KEY))

        // Restore saves the version the slider is at.
        sheet.requireDialog().findViewById<View>(R.id.restore_history_button).performClick()
        assertEquals(OLDER_REVISION, settledStoredContent(SECOND_KEY))
        assertEquals(OLDER_REVISION, paneText())
    }

    @Test
    fun historyDoesNotOpenWhileThePaneLoadsAnotherNote() {
        openNotes()
        selectInList(SECOND_KEY)
        markSynced(SECOND_KEY)
        markSynced(THIRD_KEY)
        val thirdLoad = CompletableDeferred<Unit>()
        holdPaneLoads(mapOf(THIRD_KEY to thirdLoad))

        pane().setNote(THIRD_KEY)
        idle()
        pane().showHistory()
        idle()

        assertEquals(SECOND_KEY, paneKey())
        assertEquals(null, openSheet<HistoryBottomSheetDialog>(HistoryBottomSheetDialog.TAG))

        thirdLoad.complete(Unit)
        waitUntil("the pane shows the third note") { paneKey() == THIRD_KEY && paneText() == THIRD_CONTENT }
        assertEquals(null, openSheet<HistoryBottomSheetDialog>(HistoryBottomSheetDialog.TAG))

        pane().showHistory()
        idle()
        assertEquals(true, openSheet<HistoryBottomSheetDialog>(HistoryBottomSheetDialog.TAG)?.dialog?.isShowing)
    }

    @Test
    fun restoreLeavesANoteAloneThatCameUnderTheSheet() {
        openNotes()
        markSynced(SECOND_KEY)
        selectInList(SECOND_KEY)
        pane().showHistory()
        idle()
        val sheet = openSheet<HistoryBottomSheetDialog>(HistoryBottomSheetDialog.TAG)!!
        selectOldestRevisionOfTheSecondNote(sheet)
        assertEquals(OLDER_REVISION, paneText())
        showUnderTheSheet(THIRD_KEY)

        sheet.requireDialog().findViewById<View>(R.id.restore_history_button).performClick()
        idle()

        assertEquals(null, openSheet<HistoryBottomSheetDialog>(HistoryBottomSheetDialog.TAG))
        assertEquals(THIRD_CONTENT, settledStoredContent(THIRD_KEY))
        assertEquals(SECOND_CONTENT, settledStoredContent(SECOND_KEY))
        assertEquals(THIRD_CONTENT, paneText())
    }

    @Test
    fun aNoteThatComesUnderTheHistorySheetShowsItsOwnText() {
        openNotes()
        markSynced(SECOND_KEY)
        selectInList(SECOND_KEY)
        pane().showHistory()
        idle()
        val sheet = openSheet<HistoryBottomSheetDialog>(HistoryBottomSheetDialog.TAG)!!
        selectOldestRevisionOfTheSecondNote(sheet)

        showUnderTheSheet(THIRD_KEY)
        assertEquals(THIRD_CONTENT, paneText())

        // The sheet still has the second note's versions, and none of them goes under the third note.
        sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress = 1
        idle()
        assertEquals(THIRD_CONTENT, paneText())
    }

    @Test
    fun collaboratorsStayShutForANoteALaterLoadBroughtUnderTheShareSheet() {
        openNotes()
        selectInList(SECOND_KEY)
        val thirdLoad = CompletableDeferred<Unit>()
        holdPaneLoads(mapOf(THIRD_KEY to thirdLoad))
        // Share is still on offer for the second note while the third is read.
        pane().setNote(THIRD_KEY)
        idle()
        pane().shareNote()
        idle()
        val sheet = openSheet<ShareBottomSheetDialog>(ShareBottomSheetDialog.TAG)!!
        thirdLoad.complete(Unit)
        waitUntil("the pane has the third note") { paneKey() == THIRD_KEY }
        idle()

        sheet.requireDialog().findViewById<View>(R.id.share_collaborate_button).performClick()
        idle()

        assertEquals(null, openSheet<ShareBottomSheetDialog>(ShareBottomSheetDialog.TAG))
        assertEquals(null, shadowOf(controller.get()).nextStartedActivity?.component?.className)
    }

    @Test
    fun recreatingNotesKeepsTheShareSheet() {
        openNotes()
        selectInList(SECOND_KEY)
        pane().shareNote()
        idle()

        controller.recreate()
        waitUntil("the recreated pane shows its note") { paneKey() == SECOND_KEY && paneText() == SECOND_CONTENT }
        settle()

        assertEquals(true, openSheet<ShareBottomSheetDialog>(ShareBottomSheetDialog.TAG)?.requireDialog()?.isShowing)
    }

    @Test
    fun rotatingToPortraitClosesTheShareSheetWithThePane() {
        openNotes()
        pane().shareNote()
        idle()
        assertEquals(true, openSheet<ShareBottomSheetDialog>(ShareBottomSheetDialog.TAG)?.requireDialog()?.isShowing)

        RuntimeEnvironment.setQualifiers("+port")
        controller.configurationChange()
        idle()

        assertEquals(null, openSheet<ShareBottomSheetDialog>(ShareBottomSheetDialog.TAG))
    }

    @Test
    fun returningInPortraitAfterProcessDeathClosesTheHistorySheet() {
        openNotes()
        selectInList(SECOND_KEY)
        previewOlderRevisionOfThePaneNote()

        reopenInPortraitAfterProcessDeath()

        assertEquals(null, openSheet<HistoryBottomSheetDialog>(HistoryBottomSheetDialog.TAG))
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
    }

    @Test
    fun returningInPortraitAfterProcessDeathLeavesOnlyTheNoteList() {
        openNotes()
        selectInList(SECOND_KEY)
        typeInPane(TYPED)

        reopenInPortraitAfterProcessDeath()

        assertOnlyTheNoteList()
        assertEquals(null, activatedKey())
        assertEquals(SECOND_CONTENT + TYPED, storedContent(SECOND_KEY))
        assertEquals(FIRST_CONTENT, storedContent(FIRST_KEY))
        assertEquals(THIRD_CONTENT, storedContent(THIRD_KEY))

        tapInList(THIRD_KEY)

        val editor = shadowOf(controller.get()).nextStartedActivityForResult.intent
        assertEquals(NoteEditorActivity::class.java.name, editor.component?.className)
        assertEquals(THIRD_KEY, editor.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
    }

    @Test
    fun aFullScreenPaneDoesNotKeepTheListHiddenInPortraitOrAfterwards() {
        openNotes()
        assertEquals(true, controller.get().onKeyUp(KeyEvent.KEYCODE_L, fullScreenShortcut()))
        idle()
        assertEquals(true, noteListFragment().isHidden)

        reopenInPortraitAfterProcessDeath()

        assertOnlyTheNoteList()

        turnToLandscape()
        returnFromHome()

        assertEquals(false, noteListFragment().isHidden)
    }

    @Test
    fun turningBackToLandscapeAfterReturningInPortraitOpensAWorkingPane() {
        openNotes()
        selectInList(SECOND_KEY)
        reopenInPortraitAfterProcessDeath()

        turnToLandscape()
        assertEquals(true, pane().isPlaceholderVisible())
        assertEquals(false, paneContent().requestFocus())
        selectInList(THIRD_KEY)
        assertEquals(true, paneContent().requestFocus())
        waitUntil("the pane shows the third note's text") { paneText() == THIRD_CONTENT }
        typeInPane(TYPED)

        assertEquals(THIRD_CONTENT + TYPED, settledStoredContent(THIRD_KEY))
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
    }

    @Test
    fun returningInPortraitAfterProcessDeathClosesTheShareSheet() {
        openNotes()
        pane().shareNote()
        idle()
        assertNotNull(openSheet<ShareBottomSheetDialog>(ShareBottomSheetDialog.TAG))

        reopenInPortraitAfterProcessDeath()

        assertEquals(null, openSheet<ShareBottomSheetDialog>(ShareBottomSheetDialog.TAG))
    }

    @Test
    fun returningInPortraitAfterProcessDeathClosesTheInfoSheet() {
        openNotes()
        pane().showInfo()
        idle()
        assertNotNull(openSheet<InfoBottomSheetDialog>(InfoBottomSheetDialog.TAG))

        reopenInPortraitAfterProcessDeath()

        assertEquals(null, openSheet<InfoBottomSheetDialog>(InfoBottomSheetDialog.TAG))
    }

    // E.g. half a split screen, a freeform window or a folded foldable: still landscape, but too small for two panes.
    @Test
    fun returningInASmallLandscapeWindowAfterProcessDeathLeavesOnlyTheNoteList() {
        openNotes()
        selectInList(SECOND_KEY)
        typeInPane(TYPED)

        reopenAfterProcessDeath(SMALL_LANDSCAPE)

        assertOnlyTheNoteList()
        assertEquals(SECOND_CONTENT + TYPED, storedContent(SECOND_KEY))
    }

    @Test
    fun beingRebuiltInASmallLandscapeWindowLeavesOnlyTheNoteList() {
        openNotes()
        selectInList(SECOND_KEY)
        typeInPane(TYPED)

        RuntimeEnvironment.setQualifiers(SMALL_LANDSCAPE)
        controller.recreate()
        settle()

        assertOnlyTheNoteList()
        assertEquals(SECOND_CONTENT + TYPED, storedContent(SECOND_KEY))
    }

    @Test
    fun shrinkingTheWindowBelowLargeSavesAndClosesThePane() {
        openNotes()
        selectInList(SECOND_KEY)
        typeInPane(TYPED)
        val activity = controller.get()

        resizeTo(SMALL_LANDSCAPE)

        assertSame(activity, controller.get())
        assertOnlyTheNoteList()
        assertEquals(SECOND_CONTENT + TYPED, storedContent(SECOND_KEY))

        resizeTo(LARGE_LANDSCAPE)
        selectInList(THIRD_KEY)
        waitUntil("the pane shows the third note's text") { paneText() == THIRD_CONTENT }
        typeInPane(TYPED)

        assertEquals(THIRD_CONTENT + TYPED, settledStoredContent(THIRD_KEY))
        assertEquals(SECOND_CONTENT + TYPED, storedContent(SECOND_KEY))
    }

    @Test
    fun shrinkingTheWindowUnderTheHistorySheetKeepsTheNoteAsItWas() {
        openNotes()
        selectInList(SECOND_KEY)
        previewOlderRevisionOfThePaneNote()

        resizeTo(SMALL_LANDSCAPE)

        assertOnlyTheNoteList()
        assertEquals(null, openSheet<HistoryBottomSheetDialog>(HistoryBottomSheetDialog.TAG))
        assertEquals(SECOND_CONTENT, storedContent(SECOND_KEY))
    }

    @Test
    fun shrinkingTheWindowFinishesTheActionBarOfTheLinkUnderTheCursor() {
        openNotes()
        selectInList(SECOND_KEY)
        typeInPane(LINK)
        val editor = pane()
        val content = paneContent()
        waitUntil("the pane marks the link") { content.text.getSpans(0, content.length(), URLSpan::class.java).any() }
        content.setSelection(content.length() - 3)
        waitUntil("the link's action bar shows") { linkActionBar(editor) != null }

        resizeTo(SMALL_LANDSCAPE)

        assertEquals(null, linkActionBar(editor))
    }

    @Test
    fun turningToPortraitShowsAHiddenListWhenThePaneHasNoNote() {
        openNotes()
        assertEquals(true, controller.get().onKeyUp(KeyEvent.KEYCODE_L, fullScreenShortcut()))
        // E.g. trashing the last note.
        controller.get().showDetailPlaceholder()
        idle()

        resizeTo("+port")

        assertEquals(false, noteListFragment().isHidden)
        assertOnlyTheNoteList()
    }

    @Test
    fun turningToPortraitAfterOpeningTheSearchFromAFullScreenPaneShowsTheSearch() {
        openNotes()
        assertEquals(true, controller.get().onKeyUp(KeyEvent.KEYCODE_L, fullScreenShortcut()))
        openSearch()

        resizeTo("+port")

        assertSearching("")
    }

    @Test
    fun turningToPortraitWithASearchTypedKeepsIt() {
        openNotes()
        openSearch()
        searchView().setQuery("note", true)
        idle()

        resizeTo("+port")

        assertSearching("note")
    }

    @Test
    fun turningBackToLandscapeBringsBackTheSearchANoteWasPickedFrom() {
        openNotes()
        openSearch()
        searchView().setQuery("note", true)
        settle()
        selectInList(SECOND_KEY)
        resizeTo("+port")

        resizeTo(LARGE_LANDSCAPE)

        waitUntil("the search is back") { searchItem().isActionViewExpanded }
        assertEquals("note", searchView().query.toString())
    }

    @Test
    fun turningToPortraitClosesTheInfoSheetWithThePane() {
        openNotes()
        pane().showInfo()
        idle()
        assertNotNull(openSheet<InfoBottomSheetDialog>(InfoBottomSheetDialog.TAG))

        resizeTo("+port")

        assertEquals(null, openSheet<InfoBottomSheetDialog>(InfoBottomSheetDialog.TAG))
    }

    // E.g. another theme while the tablet turns: the activity is rebuilt, in the same process.
    @Test
    fun beingRebuiltInPortraitLeavesOnlyTheNoteList() {
        openNotes()
        selectInList(SECOND_KEY)
        typeInPane(TYPED)

        RuntimeEnvironment.setQualifiers("+port")
        controller.recreate()
        settle()

        assertOnlyTheNoteList()
        assertEquals(SECOND_CONTENT + TYPED, storedContent(SECOND_KEY))
    }

    // The placeholder covers the note's fields, so typing that reached them would be stored nowhere.
    @Test
    fun leavingAListSelectionSavesThePaneNoteAndTakesTypingAwayFromItsFields() {
        openNotes()
        selectInList(SECOND_KEY)
        val content = paneContent()
        assertEquals(true, content.requestFocus())
        typeInPane(TYPED)
        val keyboard = application.getSystemService(InputMethodManager::class.java)
        keyboard.showSoftInput(content, 0)

        selectAndLeaveTheSelection(THIRD_KEY)

        assertEquals(true, pane().isPlaceholderVisible())
        assertEquals(SECOND_CONTENT + TYPED, settledStoredContent(SECOND_KEY))
        assertEquals(false, content.hasFocus())
        assertEquals(false, shadowOf(keyboard).isSoftInputVisible)
        assertEquals(false, content.requestFocus())
        assertEquals(false, paneView<View>(R.id.tag_input).requestFocus())

        selectInList(FIRST_KEY)

        assertEquals(true, content.requestFocus())
    }

    @Test
    fun aPaneRebuiltWithoutANoteKeepsItsFieldsOutOfReach() {
        openNotes()
        selectAndLeaveTheSelection(SECOND_KEY)

        controller.recreate()
        settle()

        assertEquals(true, pane().isPlaceholderVisible())
        assertEquals(false, paneContent().requestFocus())
        assertEquals(false, paneView<View>(R.id.tag_input).requestFocus())
    }

    @Test
    fun restoringARevisionAfterReturningLeavesTheFirstNoteAlone() {
        openNotes()
        selectInList(SECOND_KEY)
        val sheet = previewOlderRevisionOfThePaneNote()
        assertEquals(OLDER_REVISION, paneText())

        returnFromHome()
        sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress = 1
        idle()
        sheet.requireDialog().findViewById<View>(R.id.restore_history_button).performClick()

        assertEquals(FIRST_CONTENT, settledStoredContent(FIRST_KEY))
        assertEquals(NEWER_REVISION, settledStoredContent(SECOND_KEY))
    }

    @Test
    fun aFreshStartWithAnEmptyListOpensTheFirstNoteOnceNotesArrive() {
        openNotesWithAnEmptyList()

        saveNote(FIRST_KEY, FIRST_CONTENT, minutesAgo = 1)

        waitUntil("the pane opens the arriving note") { paneKey() == FIRST_KEY && paneText() == FIRST_CONTENT }
        waitUntil("the list activates the arriving note") { activatedKey() == FIRST_KEY }
    }

    @Test
    fun notesArrivingWhileAwayFromAnEmptyFreshStartOpenOnReturn() {
        openNotesWithAnEmptyList()
        controller.pause()
        idle()
        controller.stop()
        saveNote(FIRST_KEY, FIRST_CONTENT, minutesAgo = 1)
        waitUntil("the arriving note is stored") { storedContent(FIRST_KEY) == FIRST_CONTENT }

        controller.restart().resume()

        waitUntil("the pane opens the arriving note") { paneKey() == FIRST_KEY && paneText() == FIRST_CONTENT }
        waitUntil("the list activates the arriving note") { activatedKey() == FIRST_KEY }
    }

    @Test
    fun notesArrivingDuringASearchOpenOnlyOnceTheSearchCloses() {
        openNotesWithAnEmptyList()
        noteListFragment().searchNotes("note", true)
        saveNote(FIRST_KEY, FIRST_CONTENT, minutesAgo = 1)
        waitUntil("the search finds the arriving note") { listKeys() == listOf(FIRST_KEY) }
        settle()
        assertEquals(null, paneKey())
        assertEquals(true, pane().isPlaceholderVisible())

        noteListFragment().clearSearch()

        waitUntil("the pane opens the first note") { paneKey() == FIRST_KEY && activatedKey() == FIRST_KEY }
    }

    @Test
    fun anEmptyTagDoesNotMakeTheNextSearchOpenItsFirstResult() {
        openNotes()
        // Search shows the placeholder and drops the selection, as the search menu item does.
        controller.get().showDetailPlaceholder()
        noteListFragment().clearActivatedNote()
        val viewModel: NoteListViewModel = ReflectionHelpers.getField(noteListFragment(), "mViewModel")
        viewModel.refreshList(NoteFilter.InTag("no-such-tag"), true)
        waitUntil("the empty tag shows") { listKeys().isEmpty() }

        noteListFragment().searchNotes("note", true)
        waitUntil("the search shows its results") { listKeys().size == 3 }
        settle()

        assertEquals(null, paneKey())
        assertEquals(true, pane().isPlaceholderVisible())
    }

    @Test
    fun loggingInAgainDropsTheOldNoteAndOpensTheFirstNewOne() {
        openNotes()
        selectInList(SECOND_KEY)

        controller.get().startLoginActivity()
        controller.pause()
        idle()
        controller.stop()
        waitUntil("the old account's notes are gone") { application.mBuckets.notes.count() == 0 }
        settle()
        controller.restart().resume()
        waitUntil("the pane leaves the old account's note") { paneKey() == null && pane().isPlaceholderVisible() }

        saveNote(NEW_ACCOUNT_KEY, FIRST_CONTENT, minutesAgo = 1)

        waitUntil("the new account's first note opens") {
            paneKey() == NEW_ACCOUNT_KEY && activatedKey() == NEW_ACCOUNT_KEY
        }
    }

    // Before the first sync after logging in: the list is empty when the activity starts.
    private fun openNotesWithAnEmptyList() {
        val notes = application.mBuckets.notes
        listOf(FIRST_KEY, SECOND_KEY, THIRD_KEY).forEach { notes.get(it).delete() }
        waitUntil("the notes are removed") { notes.count() == 0 }
        settle()
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        settle()
        assertEquals(emptyList<String>(), listKeys())
        assertEquals(true, pane().isPlaceholderVisible())
    }

    // Two panes in landscape, Home, the process is killed, and the app is opened again with the tablet upright.
    private fun reopenInPortraitAfterProcessDeath() {
        reopenAfterProcessDeath("+port")
    }

    private fun reopenAfterProcessDeath(
        qualifiers: String,
        heldPaneLoads: Map<String, CompletableDeferred<Unit>> = emptyMap(),
        noteCount: Int = 3,
        changeState: (Bundle) -> Unit = {},
    ) {
        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()
        changeState(savedState)
        settle()
        RuntimeEnvironment.setQualifiers(qualifiers)
        controller = Robolectric.buildActivity(NotesActivity::class.java)
        if (heldPaneLoads.isNotEmpty()) {
            holdPaneLoadsFromTheStart(heldPaneLoads)
        }
        controller.create(savedState).start().restoreInstanceState(savedState).postCreate(savedState).resume().visible()
        waitUntil("the reopened list shows the notes") { listKeys().size == noteCount }
        settle()
    }

    // The notes whose editor was started since the last call.
    private fun openedNotes(): List<String?> = startedActivities()
        .filter { it.component?.className == NoteEditorActivity::class.java.name }
        .map { it.getStringExtra(NoteEditorFragment.ARG_ITEM_ID) }

    private fun startedActivities(): List<Intent> {
        val activity = shadowOf(controller.get())
        return generateSequence { activity.nextStartedActivity }.toList()
    }

    // The window changes its size while the activity stays, which handles that itself.
    private fun resizeWithoutResume(qualifiers: String) {
        val activity = controller.get()
        RuntimeEnvironment.setQualifiers(qualifiers)
        controller.configurationChange()
        assertSame(activity, controller.get())
    }

    // The share's note is stored while the screen is paused, so it waits for the next resume.
    private fun startWithShareStoredWhilePaused() {
        val shareIsStored = CompletableDeferred<Unit>()
        startWithShare(shareIsStored)
        waitUntil("the list is read") { listKeys().size == 3 }
        settle()
        controller.pause()
        shareIsStored.complete(Unit)
        settle()
    }

    private fun pinTheFirstNote() {
        val notes = application.mBuckets.notes
        notes.get(FIRST_KEY).apply { isPinned = true }.save()
        waitUntil("the note is pinned") { notes.get(FIRST_KEY).isPinned }
    }

    private fun usePasscode(lock: PasscodeLock) {
        previousLock = AppLockManager.getInstance().getAppLock()
        AppLockManager.getInstance().setCurrentAppLock(lock)
    }

    private fun turnToLandscape() {
        resizeTo("+land")
    }

    private fun resizeTo(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        controller.configurationChange()
        settle()
    }

    private fun assertOnlyTheNoteList() {
        assertEquals(emptyList<NoteEditorFragment>(), panes())
        assertListFillsTheScreen()
    }

    private fun typeInPane(text: String) {
        ReflectionHelpers.getField<EditText>(pane(), "mContentEditText").append(text)
        idle()
    }

    private fun selectAndLeaveTheSelection(key: String) {
        val rows = noteListFragment().mNotesAdapter.currentList
        val position = rows.indexOfFirst { it.item.simperiumKey == key }
        assertEquals(true, noteListFragment().onNoteLongClick(rows[position].item, position))
        idle()
        ReflectionHelpers.getField<ActionMode>(noteListFragment(), "actionMode").finish()
        idle()
    }

    private fun openSearch() {
        controller.get().findViewById<View>(R.id.toolbar).findViewById<View>(R.id.menu_search).performClick()
        idle()
    }

    private fun searchItem(): MenuItem = ReflectionHelpers.getField(controller.get(), "mSearchMenuItem")

    private fun searchView(): SearchView = ReflectionHelpers.getField(controller.get(), "mSearchView")

    private fun assertSearching(text: String) {
        assertOnlyTheNoteList()
        assertEquals(true, searchItem().isActionViewExpanded)
        assertEquals(text, searchView().query.toString())
        assertEquals(true, noteListFragment().isSearching)
    }

    private fun linkActionBar(editor: NoteEditorFragment): Any? = ReflectionHelpers.getField(editor, "mActionMode")

    private fun paneContent(): EditText = paneView(R.id.note_content)

    private fun <T : View> paneView(id: Int): T = pane().requireView().findViewById(id)

    private fun tapInList(key: String) {
        val rows = noteListFragment().mNotesAdapter.currentList
        val position = rows.indexOfFirst { it.item.simperiumKey == key }
        noteListFragment().onNoteClick(rows[position].item, position)
        idle()
    }

    private fun assertListFillsTheScreen() {
        val list = noteListFragment().requireView()
        assertEquals(View.VISIBLE, list.visibility)
        assertEquals((list.parent as View).width, list.width)
        assertEquals(0f, list.x)
    }

    private fun fullScreenShortcut(): KeyEvent =
        KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_L, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)

    private fun panes(): List<NoteEditorFragment> =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>()

    private fun openNotes() {
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the pane shows the first note") { paneKey() == FIRST_KEY && paneText() == FIRST_CONTENT }
        waitUntil("the list activates the first note") { activatedKey() == FIRST_KEY }
    }

    private fun openLinkedNote(key: String) {
        controller = Robolectric.buildActivity(NotesActivity::class.java, linkIntent(key)).setup()
        waitUntil("the pane shows the linked note") { paneKey() == key && activatedKey() == key }
    }

    private fun linkIntent(key: String): Intent =
        Intent(application, NotesActivity::class.java).putExtra(NotesActivity.KEY_OPEN_NOTE_ID, key)

    private fun shareIntent(): Intent = Intent(application, NotesActivity::class.java)
        .setAction(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, SHARED)

    // [shareIsStored] holds the new note back from the activity, as a slow store does.
    private fun startWithShare(
        shareIsStored: CompletableDeferred<Unit>,
        heldPaneLoads: Map<String, CompletableDeferred<Unit>> = emptyMap(),
        intent: Intent = shareIntent(),
    ) {
        controller = Robolectric.buildActivity(NotesActivity::class.java, intent)
        val activity = controller.get()
        // After Hilt's injection, and before the activity takes the repository for its streams.
        activity.addOnContextAvailableListener {
            val repository = activity.notesRepository
            activity.notesRepository = object : NotesRepository by repository {
                override suspend fun createNote(content: String, key: String?): Note {
                    shareIsStored.await()
                    return repository.createNote(content, key)
                }
            }
        }
        holdPaneLoadsFromTheStart(heldPaneLoads)
        controller.setup()
    }

    // As the pane is created, so that no read of a note can start before the hold.
    private fun holdPaneLoadsFromTheStart(gates: Map<String, CompletableDeferred<Unit>>) {
        controller.get().supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentCreated(fm: FragmentManager, f: Fragment, state: Bundle?) {
                    if (f is NoteEditorFragment) {
                        holdPaneLoads(gates)
                    }
                }
            },
            false
        )
    }

    private fun paneWatchers(): Int {
        val editText = ReflectionHelpers.getField<EditText>(pane(), "mContentEditText")
        val watchers = ReflectionHelpers.getField<List<TextWatcher>?>(editText, "mListeners")
        return watchers.orEmpty().count { it === pane() }
    }

    private fun openHeldLink(key: String): CompletableDeferred<Unit> {
        val read = CompletableDeferred<Unit>()
        whileLinkReadsAreHeld(read) { SimplenoteLinkify.openNote(controller.get(), key) }
        idle()
        return read
    }

    // A link's read takes the app's repository when it is asked for. In [action], it answers once [read] completes.
    private fun whileLinkReadsAreHeld(read: CompletableDeferred<Unit>, action: () -> Unit) {
        val entryPointClass = NotesRepositoryEntryPoint::class.java
        val repository = EntryPointAccessors.fromApplication(application, entryPointClass).notesRepository()
        val heldRepository = object : NotesRepository by repository {
            override suspend fun getNote(key: String): Note? = repository.getNote(key).also { read.await() }
        }
        val entryPoint = mock(entryPointClass)
        `when`(entryPoint.notesRepository()).thenReturn(heldRepository)
        mockStatic(EntryPointAccessors::class.java, CALLS_REAL_METHODS).use { accessors ->
            accessors.`when`<NotesRepositoryEntryPoint> {
                EntryPointAccessors.fromApplication(application, entryPointClass)
            }.thenReturn(entryPoint)
            action()
        }
    }

    private fun paneCursor(): Int = ReflectionHelpers.getField<EditText>(pane(), "mContentEditText").selectionEnd

    private fun waitForThePaneAndTheList(content: String) =
        waitUntil("the pane shows the shared note") { paneText() == content && activatedKey() == paneKey() }

    private fun assertThePaneShows(content: String) {
        assertEquals(content, paneText())
        assertEquals(paneKey(), activatedKey())
        assertEquals(content, storedContent(paneKey()!!))
    }

    // A tag no note has, so that the linked note is not in the list.
    private fun selectNewTag() {
        val tag = application.mBuckets.tags.newObject(TagUtils.hashTag(TAG_NAME))
        tag.name = TAG_NAME
        tag.save()
        val menu = controller.get().findViewById<NavigationView>(R.id.navigation_view).menu
        fun item() = (0 until menu.size()).map { menu.getItem(it) }.firstOrNull { it.title.toString() == TAG_NAME }
        waitUntil("the drawer shows the tag") { item() != null }
        menu.performIdentifierAction(item()!!.itemId, 0)
        waitUntil("the tag's list shows") { listKeys().isEmpty() }
    }

    private fun selectedTagName(): String =
        ReflectionHelpers.getField<TagsAdapter.TagMenuItem>(controller.get(), "mSelectedTag").name

    private fun selectInList(key: String) {
        tapInList(key)
        waitUntil("the pane shows $key") { paneKey() == key && activatedKey() == key }
    }

    // Two older revisions of the pane's note, with the slider on the oldest, as the history sheet shows them.
    private fun previewOlderRevisionOfThePaneNote(): HistoryBottomSheetDialog {
        val pane = pane()
        val sheet = HistoryBottomSheetDialog()
        sheet.show(pane.parentFragmentManager, ReflectionHelpers.getField<Note>(pane, "mNote"))
        selectOldestRevisionOfTheSecondNote(sheet)
        return sheet
    }

    private fun selectOldestRevisionOfTheSecondNote(sheet: HistoryBottomSheetDialog) {
        val revisions = listOf(OLDER_REVISION, NEWER_REVISION).map { content ->
            Note(SECOND_KEY).apply {
                this.content = content
                modificationDate = Calendar.getInstance()
            }
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(revisions))
        sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress = 0
        idle()
    }

    // The pane reads these notes, but only gets each one once its gate opens.
    private fun holdPaneLoads(gates: Map<String, CompletableDeferred<Unit>>) {
        val pane = pane()
        val repository = pane.notesRepository
        val heldRepository = object : NotesRepository by repository {
            override suspend fun getNote(key: String): Note? = repository.getNote(key).also { gates[key]?.await() }
        }
        ReflectionHelpers.setField(
            pane,
            "mNoteEditorStreams",
            NoteEditorStreams(heldRepository, pane.lifecycleScope),
        )
    }

    // What syncing leaves behind: the server has the stored note as its second version, so History opens for it.
    private fun markSynced(key: String) {
        val bucket = application.mBuckets.notes
        val synced = JSONObject(bucket.get(key).properties.toString())
        ReflectionHelpers.getField<GhostStorageProvider>(bucket, "mGhostStore").saveGhost(bucket, Ghost(key, 2, synced))
    }

    // The user presses Home and comes back; the tags stream emits again once the activity resumes.
    private fun returnFromHome() {
        val refreshesBefore = refreshSequence()
        // The pane's pause autosave runs before the activity stops, as it does on a device.
        controller.pause()
        idle()
        controller.stop()
        // Away for a while: whatever the pause stored lands before the activity starts again.
        settle()
        controller.restart().resume()
        // The tags stream's first emission then asks for the same list, which isn't read again.
        waitUntil("the list refreshed for the resume") { refreshSequence() > refreshesBefore }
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

    private inline fun <reified T : BottomSheetDialogBase> openSheet(tag: String): T? =
        controller.get().supportFragmentManager.findFragmentByTag(tag) as? T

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
    // Only the last note asked for is shown, so no read brings another note under an open sheet. This hands one
    // straight to the pane: what guards a sheet must hold however a note got under it.
    private fun showUnderTheSheet(key: String) {
        val repository = pane().notesRepository
        ReflectionHelpers.callInstanceMethod<Any?>(
            pane(),
            "onNoteLoaded",
            ReflectionHelpers.ClassParameter.from(Note::class.java, runBlocking { repository.getNote(key) })
        )
        idle()
    }

    private fun storedContent(key: String): String? =
        runCatching { application.mBuckets.notes.get(key).content }.getOrNull()

    // Runs any pending autosave, then lets the bucket's background store finish.
    private fun settledStoredContent(key: String): String? {
        settle()
        return storedContent(key)
    }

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

    /** A passcode is set. The real one needs a Keystore key. */
    private class PasscodeLock : DefaultAppLock(ApplicationProvider.getApplicationContext()) {
        var isPending = false

        override fun isPasswordLocked(): Boolean = true

        override fun isUnlockPending(): Boolean = isPending
    }

    companion object {
        private val SETTLE_TIME = Duration.ofMillis(12_500)
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val FIRST_KEY = "tablet-resume-first-note"
        private const val SECOND_KEY = "tablet-resume-second-note"
        private const val THIRD_KEY = "tablet-resume-third-note"
        private const val NEW_ACCOUNT_KEY = "tablet-resume-new-account-note"
        private const val FIRST_CONTENT = "First note"
        private const val SECOND_CONTENT = "Second note"
        private const val THIRD_CONTENT = "Third note"
        private const val SHARED = "Shared from another app"
        private const val ONE_PANE = "w400dp-h800dp-port"
        private const val TAG_NAME = "work"
        private const val LARGE_LANDSCAPE = "+w960dp-h600dp-large-land"
        private const val SMALL_LANDSCAPE = "+w640dp-h360dp-normal-land"
        private const val TYPED = ", typed in the pane"
        private const val LINK = " http://simplenote.com"
        private const val OLDER_REVISION = "Second note, oldest revision"
        private const val NEWER_REVISION = "Second note, newer revision"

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
