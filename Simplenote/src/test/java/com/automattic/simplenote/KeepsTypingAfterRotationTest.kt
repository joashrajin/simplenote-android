package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.SeekBar
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.marginTop
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.widgets.SimplenoteEditText
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration
import java.util.Calendar

/**
 * Whoever types while the screen turns, folds or is split can go on typing. A large screen in landscape shows the
 * editor as a pane of NotesActivity and any other screen shows it in NoteEditorActivity, so a turn can replace the
 * editor by another activity's. Neither is rebuilt by a turn that keeps the number of panes, only by a change such as
 * another density or font size. The production Simplenote application runs, because the editor loads its note from the
 * application's notes bucket.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = LARGE_LANDSCAPE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeepsTypingAfterRotationTest {
    private lateinit var application: Simplenote
    private val keyboard get() = application.getSystemService(InputMethodManager::class.java)
    private val controllers = mutableListOf<ActivityController<out AppCompatActivity>>()

    @Before
    fun storeNotes() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        saveNote(FIRST_KEY, "The first note", minutesAgo = 1)
        saveNote(KEY, CONTENT, minutesAgo = 2)
        waitUntil("the notes are stored") { application.mBuckets.notes.count() == 2 && storedContent() == CONTENT }
        RobolectricTestSync.settle()
    }

    @After
    fun close() {
        controllers.asReversed().forEach { runCatching { it.pause().stop().destroy() } }
    }

    // One pane, rebuilt

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorKeepsTheCursorTheSelectionAndTheKeyboard() {
        val editor = openEditor()
        type(editor, 6, 11)

        rebuild(editor)

        waitForNote(editor)
        assertTyping(editor, 6, 11)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorKeepsTheCursorBelowAChecklist() {
        store(CHECKLIST)
        val editor = openEditor(CHECKLIST_SHOWN)
        val cursor = CHECKLIST_SHOWN.length - 3
        type(editor, cursor)

        rebuild(editor)

        waitForNote(editor, CHECKLIST_SHOWN)
        assertTyping(editor, cursor)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorMovesTheCursorWithAChangeMadeMeanwhile() {
        val editor = openEditor()
        type(editor, 6, 11)
        val state = Bundle()
        editor.pause().saveInstanceState(state).stop().destroy()
        RobolectricTestSync.settle(Duration.ofSeconds(3))
        store("Synced " + CONTENT)

        val rebuilt = track(Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup(state))

        waitForNote(rebuilt, "Synced " + CONTENT)
        assertSelection(rebuilt, 13, 18)
        assertTrue(content(rebuilt).hasFocus())
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorLeavesTheCursorBeforeAChangeMadeMeanwhile() {
        val editor = openEditor()
        type(editor, 6, 11)
        val state = Bundle()
        editor.pause().saveInstanceState(state).stop().destroy()
        RobolectricTestSync.settle(Duration.ofSeconds(3))
        store(CONTENT + " and more")

        val rebuilt = track(Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup(state))

        waitForNote(rebuilt, CONTENT + " and more")
        assertSelection(rebuilt, 6, 11)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun anEditorRebuiltAgainBeforeItsNoteLoadedKeepsTheCursor() {
        val editor = openEditor()
        type(editor, 6, 11)

        editor.recreate()
        rebuild(editor)

        waitForNote(editor)
        assertTyping(editor, 6, 11)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorWhoseNoteIsReadAtOnceKeepsTheCursor() {
        val editor = openEditor()
        type(editor, 6, 11)

        whileNotesAreReadAtOnce { rebuild(editor) }

        waitForNote(editor)
        assertTyping(editor, 6, 11)
    }

    @Test
    fun aRebuiltPaneWhoseNoteIsReadAtOnceKeepsTheCursor() {
        val list = openPane()
        type(list, 6, 11)

        whileNotesAreReadAtOnce { rebuild(list) }

        waitForNote(list)
        assertTyping(list, 6, 11)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorOfARemovedNoteCloses() {
        val editor = openEditor()
        type(editor, 6)
        val state = Bundle()
        editor.pause().saveInstanceState(state).stop().destroy()
        RobolectricTestSync.settle(Duration.ofSeconds(3))
        application.mBuckets.notes.get(KEY).delete()
        waitUntil("the note is removed") { storedContent() == null }

        val rebuilt = track(Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup(state))

        waitUntil("the editor closes") { rebuilt.get().isFinishing }
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorLeavesAHiddenKeyboardHidden() {
        val editor = openEditor()
        type(editor, 6)
        hideKeyboard(editor)

        rebuild(editor)

        waitForNote(editor)
        assertTrue(content(editor).hasFocus())
        assertSelection(editor, 6)
        assertFalse(isKeyboardAskedFor())
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorThatWasNotTypedInTakesNoFocus() {
        val editor = openEditor()

        rebuild(editor)

        waitForNote(editor)
        assertNotTyping(editor)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorLeavesTheFocusInTheTagField() {
        val editor = openEditor()
        tagField(editor).requestFocus()

        rebuild(editor)

        waitForNote(editor)
        assertTrue(tagField(editor).hasFocus())
        assertFalse(content(editor).hasFocus())
    }

    // Two panes, rebuilt or resized

    @Test
    fun aRebuiltPaneKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openPane()
        type(list, 6, 11)

        rebuild(list)

        waitForNote(list)
        assertTyping(list, 6, 11)
    }

    @Test
    fun aRebuiltPaneLeavesAHiddenKeyboardHidden() {
        val list = openPane()
        type(list, 6)
        hideKeyboard(list)

        rebuild(list)

        waitForNote(list)
        assertCursorWithoutKeyboard(list, 6)
    }

    @Test
    fun aPaneRebuiltAsOnePaneLeavesAHiddenKeyboardHidden() {
        val list = openPane()
        type(list, 6)
        hideKeyboard(list)

        assertCursorWithoutKeyboard(openEditorOf(rebuildAsOnePane(list)), 6)
    }

    @Test
    fun aPaneTheUserComesBackToLeavesAHiddenKeyboardHidden() {
        val list = openPane()
        type(list, 6)
        hideKeyboard(list)

        leaveAndComeBack(list)

        assertCursorWithoutKeyboard(list, 6)
    }

    /** The keyboard goes with the window, which the user didn't ask for. */
    @Test
    fun aPaneThatLostItsKeyboardWhileItWasAwayAsksForItAgain() {
        val list = openPane()
        type(list, 6)

        leaveAndComeBack(list)

        assertTyping(list, 6)
        assertTyping(turnToOnePane(list), 6)
    }

    @Test
    fun theListStillKeepsClearOfTheStatusBar() {
        val list = openPane()
        val statusBar = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
            .build()

        ViewCompat.dispatchApplyWindowInsets(list.get().window.decorView, statusBar)
        idle()

        assertEquals(24, list.get().findViewById<View>(R.id.main_parent_view).marginTop)
    }

    @Test
    fun aResizedPaneKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openPane()
        type(list, 6, 11)

        turn(list, WIDER)

        waitForNote(list)
        assertTyping(list, 6, 11)
    }

    @Test
    fun aPaneTurnedToPortraitWithTwoPanesKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openPane()
        type(list, 6, 11)

        turn(list, "w600dp-h900dp-port")

        assertNull(shadowOf(list.get()).peekNextStartedActivityForResult())
        assertTyping(list, 6, 11)
    }

    @Test
    fun aPaneRebuiltAsOnePaneKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openPane()
        type(list, 6, 11)

        assertTyping(openEditorOf(rebuildAsOnePane(list)), 6, 11)
    }

    @Test
    fun aPaneRebuiltAsOnePaneWithoutTypingTakesNoFocus() {
        assertNotTyping(openEditorOf(rebuildAsOnePane(openPane())))
    }

    @Test
    fun aRebuiltPaneThatWasNotTypedInTakesNoFocus() {
        val list = openPane()

        rebuild(list)

        waitForNote(list)
        assertNotTyping(list)
    }

    @Test
    fun aRebuiltPaneOfARemovedNoteLeavesTheNextNoteAlone() {
        val list = openPane()
        type(list, 6)
        val state = Bundle()
        list.pause().saveInstanceState(state).stop().destroy()
        RobolectricTestSync.settle(Duration.ofSeconds(3))
        application.mBuckets.notes.get(KEY).delete()
        waitUntil("the note is removed") { storedContent() == null }

        val rebuilt = track(Robolectric.buildActivity(NotesActivity::class.java).setup(state))
        rebuilt.windowFocusChanged(true)
        RobolectricTestSync.settle(Duration.ofSeconds(1))

        assertEquals("The first note", shownText(rebuilt))
        assertNotTyping(rebuilt)
    }

    /** Android 15 reports a keyboard as tall as the window for a moment while the user switches keyboards. */
    @Test
    fun aKeyboardAsTallAsTheWindowLeavesThePaneFocused() {
        val list = openPane()
        type(list, 6)
        val window = list.get().findViewById<View>(android.R.id.content)

        ViewCompat.dispatchApplyWindowInsets(window, keyboardInsets(window.height))
        idle()

        assertTrue(content(list).hasFocus())
    }

    // From two panes to one and back

    @Test
    fun turningToOnePaneKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openPane()
        type(list, 6, 11)

        val editor = turnToOnePane(list)

        assertTyping(editor, 6, 11)
    }

    @Test
    fun turningToOnePaneLeavesAHiddenKeyboardHidden() {
        val list = openPane()
        type(list, 6)
        hideKeyboard(list)

        val editor = turnToOnePane(list)

        assertCursorWithoutKeyboard(editor, 6)
    }

    @Test
    fun turningToOnePaneAfterTheKeyboardCameBackShowsIt() {
        val list = openPane()
        type(list, 6)
        hideKeyboard(list)
        type(list, 8)

        val editor = turnToOnePane(list)

        assertTyping(editor, 8)
    }

    /** The system can take the keyboard away for the turn before the app hears of the turn. */
    @Test
    fun turningToOnePaneRightAfterTheKeyboardWentShowsItAgain() {
        val list = openPane()
        type(list, 6)
        reportKeyboard(list, 0)

        val editor = turnToOnePane(list)

        assertTyping(editor, 6)
    }

    @Test
    fun turningToOnePaneWithoutTypingTakesNoFocus() {
        val list = openPane()

        val editor = turnToOnePane(list)

        assertNotTyping(editor)
    }

    @Test
    fun turningToOnePaneFromTheTagFieldTakesNoFocus() {
        val list = openPane()
        tagField(list).requestFocus()

        val editor = turnToOnePane(list)

        assertNotTyping(editor)
    }

    @Test
    fun turningToOnePaneUnderTheShareSheetTakesNoFocus() {
        val list = openPane()
        type(list, 6)
        editorFragment(list).shareNote()
        idle()
        assertNotNull(list.get().supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG))

        val editor = turnToOnePane(list)

        assertNotTyping(editor)
    }

    @Test
    fun turningASharedNoteToTwoPanesKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openListWithOnePane()
        val editor = share(list)
        type(editor, 6, 11)

        turnToTwoPanes(list, editor, SHARED)

        assertTyping(list, 6, 11)
    }

    @Test
    fun turningANoteOpenedAfterAShareToTwoPanesKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openListWithOnePane()
        goBack(list, share(list))
        list.get().onNoteSelected(KEY, null, false, false)
        val editor = openEditorOf(list)
        type(editor, 6, 11)

        turnToTwoPanes(list, editor)

        assertTyping(list, 6, 11)
    }

    @Test
    fun aNoteThatLoadsLateLeavesTheTypingToTheNoteItIsFor() {
        val list = openPane()
        val state = typeAndLeave(list)
        val pane = editorFragment(list)

        pane.takeOverTyping(KEY, state)
        pane.setNote(KEY, null)
        reportLoaded(pane, application.mBuckets.notes.get(FIRST_KEY))

        waitForNote(list)
        assertTyping(list, 6)
    }

    @Test
    fun typingInANoteThatNeverLoadedEndsWithAnotherNote() = assertTypingEnds { list, _ ->
        list.get().onNoteSelected(FIRST_KEY, null, false, false)
        waitForNote(list, "The first note")
    }

    @Test
    fun typingInANoteThatNeverLoadedEndsWithoutANote() =
        assertTypingEnds { _, pane -> pane.setPlaceholderVisible(true) }

    @Test
    fun typingInANoteThatIsGoneEnds() = assertTypingEnds { _, pane -> reportLoaded(pane, null) }

    private fun assertTypingEnds(end: (ActivityController<NotesActivity>, NoteEditorFragment) -> Unit) {
        val list = openPane()
        val pane = editorFragment(list)
        pane.takeOverTyping(KEY, typeAndLeave(list))

        end(list, pane)
        list.get().onNoteSelected(KEY, null, false, false)

        waitForNote(list)
        assertNotTyping(list)
    }

    @Test
    fun turningANoteFoundInASearchToTwoPanesKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openListWithOnePane()
        search(list)
        list.get().onNoteSelected(KEY, null, false, false)
        val editor = openEditorOf(list)
        type(editor, 6, 11)

        turnToTwoPanes(list, editor)

        assertTrue(searchItem(list).isActionViewExpanded)
        assertTyping(list, 6, 11)
    }

    @Test
    fun turningANoteFoundInASearchToTwoPanesLeavesAHiddenKeyboardHidden() {
        val list = openListWithOnePane()
        search(list)
        list.get().onNoteSelected(KEY, null, false, false)
        val editor = openEditorOf(list)
        type(editor, 6)
        hideKeyboard(editor)

        turnToTwoPanes(list, editor)

        assertCursorWithoutKeyboard(list, 6)
    }

    @Test
    fun aMenuRebuiltDuringASearchKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openPaneFromASearch()

        list.get().invalidateOptionsMenu()
        RobolectricTestSync.settle(Duration.ofSeconds(1))

        assertTrue(searchItem(list).isActionViewExpanded)
        assertTyping(list, 6, 11)
    }

    /** A rebuilt list has no search, and its menu none to open again. */
    @Test
    fun aPaneRebuiltDuringASearchKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openPaneFromASearch()

        rebuild(list)

        waitForNote(list)
        RobolectricTestSync.settle(Duration.ofSeconds(1))
        assertFalse(searchItem(list).isActionViewExpanded)
        assertTyping(list, 6, 11)
    }

    private fun openPaneFromASearch(): ActivityController<NotesActivity> {
        val list = openPane()
        search(list)
        list.get().onNoteSelected(KEY, null, false, false)
        waitForNote(list)
        RobolectricTestSync.settle(Duration.ofSeconds(1))
        type(list, 6, 11)
        return list
    }

    // The cursor is one in the version that History shows, not in the note.
    @Test
    fun turningToOnePaneUnderHistoryTakesNoFocus() {
        val list = openPane()
        type(list, 6)
        openOlderVersion(list)

        val editor = turnToOnePane(list)

        assertNotTyping(editor)
    }

    @Test
    fun turningToTwoPanesUnderHistoryTakesNoFocus() {
        val list = openPane()
        val editor = turnToOnePane(list)
        type(editor, 6)
        openOlderVersion(editor)

        turnToTwoPanes(list, editor)

        assertNotTyping(list)
    }

    @Test
    fun aPaneRebuiltAsOnePaneUnderHistoryTakesNoFocus() {
        val list = openPane()
        type(list, 6)
        openOlderVersion(list)

        val editor = openEditorOf(rebuildAsOnePane(list))

        assertNotTyping(editor)
    }

    @Test
    fun turningToTwoPanesKeepsTheCursorTheSelectionAndTheKeyboard() {
        val list = openPane()
        val editor = turnToOnePane(list)
        type(editor, 6, 11)

        turnToTwoPanes(list, editor)

        assertTyping(list, 6, 11)
    }

    @Test
    fun turningToTwoPanesLeavesAHiddenKeyboardHidden() {
        val list = openPane()
        val editor = turnToOnePane(list)
        type(editor, 6)
        hideKeyboard(editor)

        turnToTwoPanes(list, editor)

        assertTrue(content(list).hasFocus())
        assertSelection(list, 6)
        assertFalse(isKeyboardAskedFor())
    }

    @Test
    fun turningToTwoPanesWithoutTypingTakesNoFocus() {
        val list = openPane()
        val editor = turnToOnePane(list)

        turnToTwoPanes(list, editor)

        assertNotTyping(list)
    }

    @Test
    fun turningThereAndBackKeepsTheCursor() {
        val list = openPane()
        type(list, 6)

        val editor = turnToOnePane(list)
        assertTyping(editor, 6)
        content(editor).text!!.insert(content(editor).selectionStart, "typed ")
        turnToTwoPanes(list, editor, CONTENT.replaceRange(6, 6, "typed "))

        assertTyping(list, 12)
    }

    @Test
    fun anotherNoteOpenedAfterTheTurnTakesNoFocus() {
        val list = openPane()
        type(list, 6)
        turnToOnePane(list).pause()

        list.get().onNoteSelected(FIRST_KEY, null, false, false)

        val next = shadowOf(list.get()).nextStartedActivityForResult.intent
        val other = track(Robolectric.buildActivity(NoteEditorActivity::class.java, next).setup())
        waitForNote(other, "The first note")
        assertNotTyping(other)
    }

    // An editor that a link or a widget opened has no note list waiting for its result.
    @Test
    @Config(qualifiers = PHONE)
    fun turningALinkedEditorToTwoPanesKeepsTheCursor() {
        val editor = openEditor()
        type(editor, 6, 11)
        turn(editor, LARGE_LANDSCAPE)
        assertTrue(editor.get().isFinishing)
        closeKeyboard(editor)

        val opened = shadowOf(editor.get()).nextStartedActivity
        assertNotNull(opened)
        val list = track(Robolectric.buildActivity(NotesActivity::class.java, opened).setup())
        list.windowFocusChanged(true)

        waitForNote(list)
        RobolectricTestSync.settle(Duration.ofSeconds(1))
        assertTyping(list, 6, 11)
    }

    // What must stay as it is

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorKeepsItsScrollPosition() {
        val long = (1..200).joinToString("\n") { "Line $it" }
        store(long)
        val editor = openEditor(long)
        val scrollView = editorFragment(editor).requireView() as NestedScrollView
        type(editor, long.indexOf("Line 60"))
        scrollView.scrollTo(0, 900)
        idle()
        assertEquals(900, scrollView.scrollY)

        rebuild(editor)

        waitForNote(editor, long)
        idle()
        assertTrue(content(editor).hasFocus())
        assertEquals(900, (editorFragment(editor).requireView() as NestedScrollView).scrollY)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aRebuiltEditorBehindThePreviewDoesNotAskForTheKeyboard() {
        val editor = openMarkdownEditor()
        type(editor, 6)
        selectPreview(editor)

        rebuild(editor)

        waitForNote(editor)
        RobolectricTestSync.settle(Duration.ofSeconds(1))
        assertTrue(editor.get().isEditorBehindPreview())
        assertFalse(isKeyboardAskedFor())
    }

    @Test
    fun turningThePreviewToTwoPanesTakesNoFocus() {
        val list = openPane()
        val editor = turnToOnePane(list)
        type(editor, 6)
        editor.get().setMarkdownEnabled(true)
        selectPreview(editor)

        turnToTwoPanes(list, editor)

        assertNotTyping(list)
    }

    @Test
    fun turningWithTheSearchOpenTakesNoFocusFromIt() {
        val list = openPane()
        type(list, 6)
        val search = searchField(list)

        turn(list, WIDER)
        RobolectricTestSync.settle(Duration.ofSeconds(1))

        assertTrue(search.hasFocus())
        assertFalse(content(list).hasFocus())
    }

    @Test
    fun aSearchOpenedWhileTheNoteLoadsKeepsTheFocus() {
        val list = openPane()
        type(list, 6)
        val state = editorFragment(list).typingState()
        assertNotNull(state)
        val search = searchField(list)

        editorFragment(list).takeOverTyping(KEY, state)
        editorFragment(list).setNote(KEY, null)

        waitForNote(list)
        assertTrue(search.hasFocus())
        assertSelection(list, 6)
    }

    @Test
    fun pickingTheNoteAgainAfterMoreTypingDoesNotGoBackToTheCursorOfTheResize() {
        val list = openPane()
        type(list, 6)
        turn(list, WIDER)
        waitForNote(list)
        content(list).append(" typed")
        content(list).setSelection(15)
        idle()

        list.get().onNoteSelected(KEY, null, false, false)

        waitForNote(list, CONTENT + " typed")
        assertNotEquals(6, content(list).selectionStart)
    }

    @Test
    fun pickingTheNoteAgainAfterAResizeTakesNoFocus() {
        val list = openPane()
        type(list, 6)
        turn(list, WIDER)
        waitForNote(list)
        content(list).clearFocus()
        closeKeyboard(list)

        list.get().onNoteSelected(KEY, null, false, false)

        waitForNote(list)
        assertNotTyping(list)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aDialogOverARebuiltEditorKeepsTheKeyboardAway() {
        val editor = openEditor()
        type(editor, 6)
        ShortcutDialogFragment.showShortcuts(editor.get(), false)
        idle()

        closeKeyboard(editor)
        val state = Bundle()
        editor.pause().saveInstanceState(state).stop().destroy()
        val rebuilt = track(Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup(state))

        waitForNote(rebuilt)
        val dialogTag = ShortcutDialogFragment.DIALOG_TAG
        assertNotNull(rebuilt.get().supportFragmentManager.findFragmentByTag(dialogTag))
        assertFalse(content(rebuilt).hasWindowFocus())
        assertTrue(content(rebuilt).hasFocus())
        assertFalse(isKeyboardAskedFor())
        rebuilt.windowFocusChanged(true)
        idle()
        assertTrue(isKeyboardAskedFor())
    }

    @Test
    fun turningToOnePaneWithATrashedNoteTakesNoFocus() {
        val note: Note = application.mBuckets.notes.get(KEY)
        note.isDeleted = true
        note.save()
        waitUntil("the note is in the trash") { application.mBuckets.notes.get(KEY).isDeleted }
        RobolectricTestSync.settle()
        val list = openPane()

        val editor = turnToOnePane(list)

        assertNotTyping(editor)
    }

    @Test
    @Config(qualifiers = PHONE)
    fun openingANoteTakesNoFocusAndANewNoteDoes() {
        assertNotTyping(openEditor())

        store("")
        val editor = track(Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup())
        editor.windowFocusChanged(true)
        waitUntil("the new note takes the focus") { content(editor).hasFocus() }
        waitUntil("the keyboard comes up") { isKeyboardAskedFor() }
    }

    /** The sheet is shown as a keyboard's user sees it, whose focus stays in the note. */
    private fun openOlderVersion(controller: ActivityController<out AppCompatActivity>) {
        val editor = editorFragment(controller)
        val sheet = HistoryBottomSheetDialog()
        sheet.show(editor.parentFragmentManager, ReflectionHelpers.getField<Note>(editor, "mNote"))
        val olderVersion = Note(KEY).apply {
            content = "An older version of the note"
            modificationDate = Calendar.getInstance()
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(olderVersion)))
        sheet.requireDialog().findViewById<SeekBar>(R.id.seek_bar).progress = 0
        idle()
        assertEquals("An older version of the note", content(controller).text.toString())
        assertTrue(content(controller).hasFocus())
    }

    private fun openMarkdownEditor(): ActivityController<NoteEditorActivity> {
        val note: Note = application.mBuckets.notes.get(KEY)
        note.isMarkdownEnabled = true
        note.save()
        waitUntil("the note has Markdown") { application.mBuckets.notes.get(KEY).isMarkdownEnabled }
        RobolectricTestSync.settle()
        val intent = editorIntent().putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
        val editor = track(Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup())
        editor.windowFocusChanged(true)
        waitForNote(editor)
        return editor
    }

    private fun selectPreview(editor: ActivityController<NoteEditorActivity>) {
        editor.get().findViewById<ViewPager2>(R.id.pager).currentItem = 1
        RobolectricTestSync.settle(Duration.ofSeconds(1))
        assertTrue(editor.get().isEditorBehindPreview())
    }

    private fun searchItem(list: ActivityController<NotesActivity>): MenuItem =
        list.get().findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.menu_search)

    private fun search(list: ActivityController<NotesActivity>) {
        searchItem(list).expandActionView()
        (searchItem(list).actionView as SearchView).setQuery("Alpha", false)
        RobolectricTestSync.settle(Duration.ofSeconds(1))
        assertTrue(list.get().getNoteListFragment().isSearching)
    }

    private fun share(list: ActivityController<NotesActivity>): ActivityController<NoteEditorActivity> {
        val text = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, SHARED)
        list.newIntent(text)
        waitUntil("the shared note opens") { shadowOf(list.get()).peekNextStartedActivityForResult() != null }
        return openEditorOf(list, SHARED)
    }

    private fun goBack(list: ActivityController<NotesActivity>, editor: ActivityController<NoteEditorActivity>) {
        closeKeyboard(editor)
        editor.windowFocusChanged(false)
        editor.get().finish()
        editor.pause()
        list.restart().resume()
        list.windowFocusChanged(true)
        editor.stop().destroy()
        RobolectricTestSync.settle(Duration.ofSeconds(1))
    }

    private fun typeAndLeave(list: ActivityController<NotesActivity>): Bundle? {
        type(list, 6)
        val state = editorFragment(list).typingState()
        assertNotNull(state)
        content(list).clearFocus()
        closeKeyboard(list)
        return state
    }

    private fun reportLoaded(editor: NoteEditorFragment, note: Note?) {
        ReflectionHelpers.callInstanceMethod<Unit>(editor, "onNoteLoaded", ClassParameter.from(Note::class.java, note))
    }

    private fun searchField(list: ActivityController<NotesActivity>): View {
        val item = searchItem(list)
        item.expandActionView()
        idle()
        val field = item.actionView!!.findViewById<View>(androidx.appcompat.R.id.search_src_text)
        field.requestFocus()
        assertTrue(field.hasFocus())
        return field
    }

    private fun rebuild(controller: ActivityController<out AppCompatActivity>) {
        closeKeyboard(controller)
        controller.recreate()
        controller.windowFocusChanged(true)
    }

    /** Reads notes without suspending, as withContext() does if the read is done before its caller would suspend. */
    private fun whileNotesAreReadAtOnce(action: () -> Unit) {
        val readAtOnce = object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentPreCreated(manager: FragmentManager, fragment: Fragment, state: Bundle?) {
                if (fragment !is NoteEditorFragment) return
                val repository = fragment.notesRepository
                fragment.notesRepository = object : NotesRepository by repository {
                    override suspend fun getNote(key: String): Note? = runBlocking { repository.getNote(key) }
                }
            }
        }
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                (activity as? AppCompatActivity)?.supportFragmentManager
                    ?.registerFragmentLifecycleCallbacks(readAtOnce, false)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        application.registerActivityLifecycleCallbacks(callbacks)
        try {
            action()
        } finally {
            application.unregisterActivityLifecycleCallbacks(callbacks)
        }
    }

    private fun openEditor(text: String = CONTENT): ActivityController<NoteEditorActivity> {
        val editor = track(Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup())
        editor.windowFocusChanged(true)
        waitForNote(editor, text)
        return editor
    }

    private fun editorIntent() =
        Intent(application, NoteEditorActivity::class.java).putExtra(NoteEditorFragment.ARG_ITEM_ID, KEY)

    private fun openListWithOnePane(): ActivityController<NotesActivity> {
        RuntimeEnvironment.setQualifiers(PORTRAIT)
        val list = track(Robolectric.buildActivity(NotesActivity::class.java).setup())
        list.windowFocusChanged(true)
        RobolectricTestSync.settle(Duration.ofSeconds(1))
        return list
    }

    private fun openPane(): ActivityController<NotesActivity> {
        val list = track(Robolectric.buildActivity(NotesActivity::class.java).setup())
        list.windowFocusChanged(true)
        waitUntil("the pane opens the first note") { shownText(list) == "The first note" }
        list.get().onNoteSelected(KEY, null, false, false)
        waitForNote(list)
        return list
    }

    private fun turnToOnePane(list: ActivityController<NotesActivity>): ActivityController<NoteEditorActivity> {
        turn(list, PORTRAIT)
        return openEditorOf(list)
    }

    private fun rebuildAsOnePane(list: ActivityController<NotesActivity>): ActivityController<NotesActivity> {
        val state = Bundle()
        closeKeyboard(list)
        list.pause().saveInstanceState(state).stop().destroy()
        RuntimeEnvironment.setQualifiers(PORTRAIT)
        val rebuilt = track(Robolectric.buildActivity(NotesActivity::class.java).setup(state))
        rebuilt.windowFocusChanged(true)
        waitUntil("the note opens again") { shadowOf(rebuilt.get()).peekNextStartedActivityForResult() != null }
        return rebuilt
    }

    private fun openEditorOf(
        list: ActivityController<NotesActivity>,
        text: String = CONTENT,
    ): ActivityController<NoteEditorActivity> {
        val opened = shadowOf(list.get()).nextStartedActivityForResult.intent
        assertEquals(NoteEditorActivity::class.java.name, opened.component?.className)
        startedEditor = opened
        closeKeyboard(list)
        list.windowFocusChanged(false)
        list.pause()

        val editor = track(Robolectric.buildActivity(NoteEditorActivity::class.java, opened).setup())
        // An editor that nobody waits for opens the note list itself.
        shadowOf(editor.get()).setCallingActivity(list.get().componentName)
        editor.windowFocusChanged(true)
        list.stop()
        waitForNote(editor, text)
        return editor
    }

    private fun turnToTwoPanes(
        list: ActivityController<NotesActivity>,
        editor: ActivityController<NoteEditorActivity>,
        text: String = CONTENT,
    ) {
        turn(editor, LARGE_LANDSCAPE)
        val result = shadowOf(editor.get())
        assertTrue(editor.get().isFinishing)
        assertEquals(Activity.RESULT_OK, result.resultCode)
        closeKeyboard(editor)
        editor.windowFocusChanged(false)
        editor.pause()

        list.restart()
        list.configurationChange()
        shadowOf(list.get()).receiveResult(startedEditor, Activity.RESULT_OK, result.resultIntent)
        list.resume()
        list.windowFocusChanged(true)
        editor.stop().destroy()
        waitForNote(list, text)
        RobolectricTestSync.settle(Duration.ofSeconds(1))
    }

    private fun turn(controller: ActivityController<out AppCompatActivity>, qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        controller.configurationChange()
        idle()
    }

    private lateinit var startedEditor: Intent

    private fun type(controller: ActivityController<out AppCompatActivity>, start: Int, end: Int = start) {
        assertTrue(content(controller).requestFocus())
        content(controller).setSelection(start, end)
        keyboard.showSoftInput(content(controller), 0)
        reportKeyboard(controller, 300)
        idle()
        assertFalse(editorFragment(controller).isKeyboardDismissed())
    }

    private fun hideKeyboard(controller: ActivityController<out AppCompatActivity>) {
        keyboard.hideSoftInputFromWindow(content(controller).windowToken, 0)
        reportKeyboard(controller, 0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    }

    /** From the top of the window, as the system does, because not every view passes the insets on to the editor. */
    private fun reportKeyboard(controller: ActivityController<out AppCompatActivity>, height: Int) {
        ViewCompat.dispatchApplyWindowInsets(controller.get().window.decorView, keyboardInsets(height))
    }

    private fun leaveAndComeBack(controller: ActivityController<out AppCompatActivity>) {
        controller.windowFocusChanged(false)
        controller.pause()
        closeKeyboard(controller)
        reportKeyboard(controller, 0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        controller.stop().restart().resume()
        controller.windowFocusChanged(true)
        RobolectricTestSync.settle(Duration.ofSeconds(1))
    }

    // The system closes the keyboard along with its window, and Robolectric's keyboard stays open.
    private fun closeKeyboard(controller: ActivityController<out AppCompatActivity>) {
        keyboard.hideSoftInputFromWindow(controller.get().window.decorView.windowToken, 0)
        assertFalse(isKeyboardAskedFor())
    }

    private fun keyboardInsets(height: Int): WindowInsetsCompat = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
        .setVisible(WindowInsetsCompat.Type.ime(), height > 0)
        .build()

    private fun assertTyping(controller: ActivityController<out AppCompatActivity>, start: Int, end: Int = start) {
        assertTrue("the note has no focus", content(controller).hasFocus())
        assertSelection(controller, start, end)
        assertTrue("the keyboard was not asked for", isKeyboardAskedFor())
    }

    private fun assertCursorWithoutKeyboard(controller: ActivityController<out AppCompatActivity>, cursor: Int) {
        assertTrue("the note has no focus", content(controller).hasFocus())
        assertSelection(controller, cursor)
        assertFalse("the keyboard was asked for", isKeyboardAskedFor())
    }

    private fun assertSelection(controller: ActivityController<out AppCompatActivity>, start: Int, end: Int = start) =
        assertEquals(start to end, content(controller).let { it.selectionStart to it.selectionEnd })

    private fun assertNotTyping(controller: ActivityController<out AppCompatActivity>) {
        RobolectricTestSync.settle(Duration.ofSeconds(1))
        assertFalse("the note took the focus", content(controller).hasFocus())
        assertFalse("the keyboard was asked for", isKeyboardAskedFor())
    }

    private fun isKeyboardAskedFor(): Boolean = shadowOf(keyboard).isSoftInputVisible

    private fun editorFragment(controller: ActivityController<out AppCompatActivity>): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun content(controller: ActivityController<out AppCompatActivity>): SimplenoteEditText =
        editorFragment(controller).requireView().findViewById(R.id.note_content)

    private fun tagField(controller: ActivityController<out AppCompatActivity>): EditText =
        editorFragment(controller).requireView().findViewById(R.id.tag_input)

    private fun shownText(controller: ActivityController<out AppCompatActivity>): String? =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>()
            .singleOrNull { it.view != null }
            ?.takeIf { !ReflectionHelpers.getField<Boolean>(it, "mIsLoadingNote") }
            ?.requireView()?.findViewById<SimplenoteEditText>(R.id.note_content)?.plainTextContent

    private fun waitForNote(controller: ActivityController<out AppCompatActivity>, text: String = CONTENT) {
        val plain = if (text == CHECKLIST_SHOWN) CHECKLIST else text
        waitUntil("the editor shows the note") { shownText(controller) == plain }
        RobolectricTestSync.settle()
    }

    private fun <T : AppCompatActivity> track(controller: ActivityController<T>) =
        controller.also { controllers.add(it) }

    private fun saveNote(key: String, text: String, minutesAgo: Int) {
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = text
        note.modificationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -minutesAgo) }
        note.creationDate = note.modificationDate
        note.save()
    }

    private fun store(text: String) {
        val note: Note = application.mBuckets.notes.get(KEY)
        note.content = text
        note.modificationDate = Calendar.getInstance()
        note.save()
        waitUntil("the change is stored") { storedContent() == text }
        RobolectricTestSync.settle()
    }

    private fun storedContent(): String? = runCatching { application.mBuckets.notes.get(KEY).content }.getOrNull()

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (true) {
            idle()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) throw AssertionError("Timed out waiting until $what")
            Thread.sleep(20)
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val KEY = "typing-test-note"
        private const val FIRST_KEY = "typing-test-first-note"
        private const val SHARED = "Alpha shared text"
        private const val CONTENT = "Alpha gamma delta\nand a second line"
        private const val CHECKLIST = "- [ ] milk\n- [x] bread\nlast line"

        // Each checkbox takes one character.
        private const val CHECKLIST_SHOWN = "# milk\n# bread\nlast line"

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

private const val LARGE_LANDSCAPE = "w853dp-h533dp-large-land"
private const val WIDER = "+w1000dp-h533dp"

// Below 600dp, from where a portrait window may have two panes as well.
private const val PORTRAIT = "w533dp-h853dp-large-port"
private const val PHONE = "w400dp-h800dp-normal-port"
