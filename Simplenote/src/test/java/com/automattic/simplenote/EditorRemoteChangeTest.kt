package com.automattic.simplenote

import android.view.Menu
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.PopupMenu
import android.widget.TextView
import com.automattic.simplenote.models.getUnstored
import com.automattic.simplenote.widgets.CheckableSpan
import com.google.android.material.chip.Chip
import org.json.JSONArray
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Changes from other devices reach a note that is open in the editor. What is typed here and what was changed there
 * both have to stay, in the editor, in the app and on the server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorRemoteChangeTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun twoChangesInOneMessageBothStayWhenTheEditorHasNothingNew() {
        app.open(NOTE)
        app.changesToEditor.isHolding = true

        app.changeElsewhere(editTitle, editMiddle)
        app.waitUntilReceived()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph, changed.\n\nLast paragraph.")
    }

    @Test
    fun typingOnTopOfAChangeThatIsNotShownYetKeepsBoth() {
        app.open(NOTE)
        app.changesToEditor.isHolding = true
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()

        app.type(" Mine.")
        app.changeElsewhere(editMiddle)
        app.waitUntilReceived()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph, changed.\n\nLast paragraph. Mine.")
    }

    @Test
    fun aChangeThatComesTwiceIsShownByTheEditor() {
        app.open(NOTE)
        app.server.holdsEntities = true
        app.changesToEditor.isHolding = true

        app.changeElsewhereAndSendItTwice(editTitle)
        app.waitUntil("the second one is refused") {
            app.server.requests.any { it.endsWith(":e:${SyncedEditor.KEY}.2") }
        }
        app.settle()

        assertEquals(editTitle(NOTE), app.text())
    }

    @Test
    fun typedTextThatOneChangeTookSurvivesTheNext() {
        app.open(NOTE)
        app.type(" Mine.")
        app.changesToEditor.isHolding = true

        app.changeElsewhere(editTitle, editMiddle)
        app.waitUntilReceived()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph, changed.\n\nLast paragraph. Mine.")
    }

    @Test
    fun aSaveStillWaitingToBeStoredSurvivesAChange() {
        app.open(NOTE)
        val releaseStore = holdStores()
        app.type(" Mine.")
        app.pane().saveNoteNow()
        app.changesToEditor.isHolding = true

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        releaseStore()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph. Mine.")
    }

    @Test
    fun aSaveStillWaitingToBeStoredSurvivesTwoChanges() {
        app.open(NOTE)
        val releaseStore = holdStores()
        app.type(" Mine.")
        app.pane().saveNoteNow()
        app.changesToEditor.isHolding = true

        app.changeElsewhere(editTitle, editMiddle)
        app.waitUntilReceived()
        releaseStore()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph, changed.\n\nLast paragraph. Mine.")
    }

    @Test
    fun lettersTypedAfterAChangeTookTheTextAreKept() {
        app.open(NOTE)
        app.changesToEditor.isHolding = true
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()

        app.type(" Late.")
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph. Late.")
    }

    @Test
    fun lettersTypedIntoTextThatAChangeRemovedAreKeptInANewNote() {
        app.open(TRIP)
        app.changesToEditor.isHolding = true
        app.changeElsewhere({ TRIP_WITHOUT_TENT })
        app.waitUntilReceived()

        app.type("small ", before = "stove")
        app.settle()

        assertEverywhere(TRIP_WITHOUT_TENT)
        assertKeptElsewhere("small stove")
    }

    @Test
    fun whenTheTextCannotBeMergedTheTypingIsKeptAndTheOtherEditStays() {
        app.open(TRIP)
        app.type("small ", before = "stove")

        app.changeElsewhere({ TRIP_WITHOUT_TENT })
        app.waitUntilReceived()
        app.settle()

        assertEverywhere(TRIP_WITHOUT_TENT)
        assertKeptElsewhere("small stove")
    }

    @Test
    fun anUnsentEditAndAClashingChangeMakeOneNewNote() = assertOneNewNoteFromAClash {}

    @Test
    fun aClashWhileTheOpenEditorIsStoppedMakesOneNewNote() =
        assertOneNewNoteFromAClash { app.controller.pause().stop() }

    private fun assertOneNewNoteFromAClash(beforeTheChange: () -> Unit) {
        app.open("Shopping\nbuy milk today")
        app.server.holdsChanges = true
        app.editor().text!!.apply { replace(indexOf("milk"), indexOf("milk") + "milk".length, "bread") }
        app.pane().saveNoteNow()
        app.waitUntil("the edit is stored") { app.storedContent() == "Shopping\nbuy bread today" }
        beforeTheChange()

        app.changeElsewhere({ it.replace("milk", "eggs") })
        app.waitUntilReceived()
        app.server.sendHeldChanges()
        app.settle()

        assertEquals("on the server", "Shopping\nbuy eggs today", app.serverContent())
        assertEquals("in the app", "Shopping\nbuy eggs today", app.storedContent())
        assertEquals(listOf("Shopping\nbuy bread today"), app.otherNotes())
    }

    @Test
    fun aCursorAtTheEndStaysAtTheEnd() {
        app.open(NOTE)
        app.editor().requestFocus()
        app.editor().setSelection(app.editor().length())

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.settle()

        assertEquals(app.editor().length(), app.editor().selectionStart)
    }

    @Test
    fun aCursorAfterACheckboxStaysWhereItIs() {
        app.open("Title\n- [ ] milk\nshopping list for today")
        app.editor().requestFocus()
        app.editor().setSelection(app.editor().text.toString().indexOf("shopping"))

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.settle()

        assertEquals(app.editor().text.toString().indexOf("shopping"), app.editor().selectionStart)
    }

    @Test
    fun aCursorStaysByItsWordWhenTextIsAddedBeforeAndAfterIt() {
        app.open(NOTE)
        app.editor().requestFocus()
        app.editor().setSelection(NOTE.indexOf(" paragraph.\n\nLast"))

        app.changeElsewhere({ "${editTitle(it)} And more." })
        app.waitUntilReceived()
        app.settle()

        val expected = app.editor().text.toString().indexOf(" paragraph.\n\nLast")
        assertEquals(expected to expected, app.editor().selectionStart to app.editor().selectionEnd)
    }

    @Test
    fun aSelectionStaysOnItsWordWhenTextIsAddedBeforeAndAfterIt() {
        app.open(NOTE)
        app.editor().requestFocus()
        app.editor().setSelection(NOTE.indexOf("Middle"), NOTE.indexOf("Middle") + "Middle".length)

        app.changeElsewhere({ "${editTitle(it)} And more." })
        app.waitUntilReceived()
        app.settle()

        val editor = app.editor()
        assertEquals("Middle", editor.text.toString().substring(editor.selectionStart, editor.selectionEnd))
    }

    @Test
    fun aSelectionWhoseTextAnotherDeviceRewroteDoesNotReachIntoOtherLines() {
        val note = "Todo\nbuy milk\n" + (1..60).joinToString("") { "Line $it of the note is here\n" } + "buy bread"
        app.open(note)
        app.editor().requestFocus()
        app.editor().setSelection(5, 8)

        app.changeElsewhere({ it.replace("buy milk", "get eggs") })
        app.waitUntilReceived()
        app.settle()

        assertEquals(8 to 8, app.editor().selectionStart to app.editor().selectionEnd)
    }

    @Test
    fun aNoteDeletedForGoodElsewhereKeepsTheTypingAndCloses() {
        app.open(NOTE)
        app.type(" Mine.")

        app.deleteElsewhere()

        app.waitUntil("the editor closes") { app.activity.isFinishing }
        assertKeptElsewhere("Last paragraph. Mine.")
    }

    @Test
    fun aNoteTrashedAndThenDeletedForGoodElsewhereKeepsTheTyping() =
        assertTypingKeptWhenDeletedAfter { app.changeNoteElsewhere({ it.put("deleted", true) }) }

    @Test
    fun aNoteChangedAndThenDeletedForGoodElsewhereKeepsTheTyping() =
        assertTypingKeptWhenDeletedAfter { app.changeElsewhere(editTitle) }

    @Test
    fun aNoteChangedWhileAwayAndThenDeletedForGoodKeepsTheTyping() = assertTypingKeptWhenDeletedAfter {
        app.controller.pause()
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.controller.resume()
    }

    private fun assertTypingKeptWhenDeletedAfter(change: () -> Unit) {
        app.open(NOTE)
        app.type(" Mine.")
        app.settle()
        change()
        app.waitUntilReceived()
        app.settle()

        app.deleteElsewhere()

        app.waitUntil("the editor closes") { app.activity.isFinishing }
        assertKeptElsewhere("Last paragraph. Mine.")
    }

    @Test
    fun aNoteWithNothingTypedThatIsChangedAndDeletedElsewhereLeavesNoCopy() {
        app.open(NOTE)
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.settle()

        app.deleteElsewhere()

        app.waitUntil("the editor closes") { app.activity.isFinishing }
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    @Test
    fun typingThatAlreadyHasANewNoteGetsNoSecondOneWhenTheNoteIsDeleted() {
        app.open(TRIP)
        app.type("small ", before = "stove")
        app.changeElsewhere({ TRIP_WITHOUT_TENT })
        app.waitUntilReceived()
        app.settle()

        app.deleteElsewhere()

        app.waitUntil("the editor closes") { app.activity.isFinishing }
        assertEquals(1, app.otherNotes().count { "small stove" in it })
    }

    @Test
    fun publishingDoesNotDropTextThatIsAutosavedWhileTheNoteIsRead() {
        app.open(NOTE)
        app.type(" Mine.")
        app.changesToEditor.isHolding = true
        ReflectionHelpers.callInstanceMethod<Unit>(
            app.pane(),
            "setPublishedNote",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true)
        )
        // The publish reads the database only once no save of the note waits to be stored.
        app.waitUntil("the publish can read the stored note") { app.notes.getUnstored(SyncedEditor.KEY) == null }
        // The autosave comes between the publish reading the note and saving it.
        var isAutosaved = false
        app.afterNextRead {
            app.idleFor(Duration.ofSeconds(3))
            app.waitUntil("the typing is autosaved") { app.storedContent()?.endsWith(" Mine.") == true }
            isAutosaved = true
        }
        app.changesToEditor.runHeld()
        // A failure in there would only reach the coroutine that publishes.
        assertTrue("the autosave came between", isAutosaved)
        app.settle()

        assertEverywhere("$NOTE Mine.")
    }

    // The editor writes this box as "- [ ]", which isn't something that was typed.
    @Test
    fun aTickOnABoxWrittenAnotherWayArrivesAsItIs() {
        app.open("Title\n\n- [] milk")

        app.changeElsewhere({ it.replace("- []", "- [x]") })
        app.waitUntilReceived()
        app.settle()

        assertEverywhere("Title\n\n- [x] milk")
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    // An undo gets the boxes back from the editor's own log of changes, and a change from elsewhere replaces the text.
    @Test
    fun aChecklistUndoneAndAutosavedKeepsItsBoxesAndTextWhenAChangeArrives() {
        app.open("Shopping\n- [x] milk\n- [ ] eggs")
        app.editor().requestFocus()
        app.editor().setSelection(app.editor().text.toString().indexOf("milk") + "milk".length)
        app.editor().onCreateInputConnection(EditorInfo())!!.commitText("\n", 1)
        app.settle()
        assertEverywhere("Shopping\n- [x] milk\n- [ ] \n- [ ] eggs")

        assertTrue(app.editor().onTextContextMenuItem(android.R.id.undo))
        app.settle()
        assertEverywhere("Shopping\n- [x] milk\n- [ ] eggs")

        app.changeElsewhere({ it.replace("Shopping", "Big shopping").replace("- [ ] eggs", "- [x] eggs") })
        app.waitUntilReceived()
        app.settle()

        assertEverywhere("Big shopping\n- [x] milk\n- [x] eggs")
        assertEquals("the ticks of the boxes in the editor", listOf(true, true), boxTicks())
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    // Simperium's own merge patches by characters, and put typed words into the middle of others here.
    @Test
    fun wordsTypedOnNeighbouringLinesStayWholeWhenAWordArrivesBetweenThem() {
        app.open("line7.\nline8.\nline9.")
        app.type(" t1x", before = "\nline8.")
        app.type(" t2x", before = "\nline9.")

        app.changeElsewhere({ it.replace("line8.", "r1x line8.") })
        app.waitUntilReceived()
        app.settle()

        assertEverywhere("line7. t1x\nr1x line8. t2x\nline9.")
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    @Test
    fun amountsTypedOnAListStayWholeWhenTheOtherDeviceAddsAWord() {
        app.open("milk\neggs\nbread")
        app.type(" 2l", before = "\neggs")
        app.type(" 12", before = "\nbread")

        app.changeElsewhere({ it.replace("eggs", "fresh eggs") })
        app.waitUntilReceived()
        app.settle()

        assertEverywhere("milk 2l\nfresh eggs 12\nbread")
    }

    @Test
    fun aWordBothDevicesChangedKeepsTheOtherOneWholeAndTheTypingInANewNote() {
        app.open(TRIP)
        app.type("s", before = " and the stove")

        app.changeElsewhere({ it.replace("tent", "tarp") })
        app.waitUntilReceived()
        app.settle()

        assertEverywhere(TRIP.replace("tent", "tarp"))
        assertKeptElsewhere("tents")
    }

    @Test
    fun bothDevicesFillingTheEmptyLastLineKeepsBothLines() =
        assertBothKept("Title\n\nBread\n", "Mine", "Theirs", "Title\n\nBread\nMine\nTheirs")

    @Test
    fun bothDevicesFillingAnEmptyChecklistItemKeepsBothItems() =
        assertBothKept("Shopping\n- [ ] ", "milk", "bread", "Shopping\n- [ ] milk\n- [ ] bread")

    private fun assertBothKept(content: String, mine: String, theirs: String, expected: String) {
        app.open(content)
        app.type(mine)

        app.changeElsewhere({ it + theirs })
        app.waitUntilReceived()
        app.settle()

        assertEverywhere(expected)
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    @Test
    fun aRevisionLookedAtIsNotTakenForTypingWhenTheNoteIsDeletedElsewhere() {
        openHistory()
        app.changeElsewhere(editMiddle)
        app.waitUntilReceived()
        app.settle()
        app.pane().onHistoryCancelClicked()
        app.settle()

        app.deleteElsewhere()

        app.waitUntil("the editor closes") { app.activity.isFinishing }
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    @Test
    fun typingFromBeforeHistoryWasOpenedIsKeptWhenTheNoteIsDeletedElsewhere() {
        openHistory(typed = " Mine.")
        app.pane().onHistoryCancelClicked()
        app.settle()

        app.deleteElsewhere()

        app.waitUntil("the editor closes") { app.activity.isFinishing }
        assertKeptElsewhere("Last paragraph. Mine.")
    }

    @Test
    fun aRestoredRevisionIsKeptWhenTheNoteIsDeletedElsewhere() {
        openHistory()
        app.pane().onHistoryRestoreClicked()
        app.settle()

        app.deleteElsewhere()

        app.waitUntil("the editor closes") { app.activity.isFinishing }
        assertKeptElsewhere("An older paragraph.")
    }

    /** Opens the history of the note, which has a version before this one, and looks at that. */
    private fun openHistory(typed: String? = null) {
        app.open(NOTE)
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.settle()
        typed?.let { app.type(it) }
        app.settle()
        holdSheetAnimations()
        app.pane().showHistory()
        app.idle()
        app.pane().onHistoryUpdateNote("Title\n\nAn older paragraph.")
    }

    // Another window of the same note changed it and left, while offline. This editor still shows the older text.
    @Test
    fun textThatOnlyTheStoredNoteHadGoesToTheNewNoteOnAConflict() {
        changeInAnotherWindowOffline()

        app.changeElsewhere({ it.replace("tent", "tarp") })
        app.waitUntilReceived()

        assertOtherWindowsTextKept()
    }

    @Test
    fun textThatOnlyTheStoredNoteHadIsKeptWhenTheEditorClosesDuringTheMerge() {
        changeInAnotherWindowOffline()

        app.changeElsewhereUpToTheMerge { it.replace("tent", "tarp") }
        removePane()
        app.waitUntilReceived()

        app.server.sendHeldChanges()
        app.waitUntil("the other window's text is kept") { app.otherNotes().any { "tents" in it } }
    }

    @Test
    fun textTypedDuringTheMergeAndTextOnlyTheStoredNoteHadAreBothKept() {
        changeInAnotherWindowOffline()

        app.changeElsewhereUpToTheMerge { it.replace("tent", "tarp") }
        app.type("pole", before = " and the stove")
        app.finishChangeElsewhere()
        app.waitUntilReceived()

        assertKeptElsewhere("tentpole")
        assertOtherWindowsTextKept()
    }

    private fun changeInAnotherWindowOffline() {
        app.open(TRIP)
        app.server.holdsChanges = true
        app.notes.get(SyncedEditor.KEY).apply { content = TRIP.replace("tent", "tents") }.save()
        app.waitUntil("the other window's save is stored") { app.storedContent()!!.contains("tents") }
        app.waitUntilSent()
        app.idle()
        assertEquals("the editor still shows the older text", TRIP, app.text())
    }

    private fun assertOtherWindowsTextKept() {
        app.server.sendHeldChanges()
        app.settle()

        assertEverywhere(TRIP.replace("tent", "tarp"))
        assertKeptElsewhere("tents")
    }

    @Test
    fun aHalfTypedTagSurvivesAChange() {
        app.open(NOTE)
        tagInput().requestFocus()
        tagInput().setText("wor")

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.settle()

        assertEquals("wor", tagInput().text.toString())
    }

    @Test
    fun aTagAddedBeforeTheChangeIsShownDoesNotRemoveIt() {
        app.open(NOTE)
        app.changesToEditor.isHolding = true
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()

        app.pane().onTagAdded("work")
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph.")
        assertEquals(listOf("work"), app.serverTags())
    }

    @Test
    fun aTagRemovedBeforeTheChangeIsShownDoesNotRemoveIt() {
        app.open(NOTE, tags = listOf("work"))
        app.changesToEditor.isHolding = true
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()

        val chips = ReflectionHelpers.getField<ViewGroup>(app.pane(), "mTagChips")
        (chips.getChildAt(0) as Chip).performCloseIconClick()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph.")
        assertEquals(emptyList<String>(), app.serverTags())
    }

    @Test
    fun aTagAddedInTheOpenEditorOfflineStaysBesideATagAndPinFromElsewhere() {
        app.open(NOTE, tags = listOf("work"))
        app.disconnect()
        app.pane().onTagAdded("home")
        app.waitUntil("the tag is stored") { app.notes.get(SyncedEditor.KEY).tags == listOf("work", "home") }

        app.changeWhileDisconnected {
            it.put("tags", JSONArray(listOf("work", "trip"))).put("systemTags", JSONArray(listOf("pinned")))
        }
        app.reconnect()
        app.settle()

        assertEquals(listOf("work", "trip", "home"), app.serverTags())
        assertEquals(listOf("work", "trip", "home"), app.notes.get(SyncedEditor.KEY).tags)
        assertTrue(app.notes.get(SyncedEditor.KEY).isPinned)
    }

    @Test
    fun pinningDoesNotUndoTextThatIsStoredMeanwhile() {
        app.open(NOTE)
        app.changesToEditor.isHolding = true
        val pin = PopupMenu(app.activity, app.activity.window.decorView).menu.add(0, R.id.menu_pin, 0, "")
        pin.isCheckable = true
        app.type(" Mine.")
        app.activity.onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, pin)
        app.waitUntil("the pin waits to be stored") { app.changesToEditor.heldCount > 0 }
        // Until the typed text is stored, the pin takes it from memory and reads nothing for afterNextRead to see.
        app.waitUntil("the pin will read the database") { app.notes.getUnstored(SyncedEditor.KEY) == null }

        // The autosave comes due between the pin reading the note and storing it.
        var isAutosaved = false
        app.afterNextRead {
            app.pane().saveNoteNow()
            isAutosaved = true
        }
        // Only the pin, which was held first, so that the read is its own.
        app.changesToEditor.runNextHeld()
        assertTrue("the autosave came between", isAutosaved)
        app.settle()

        assertEverywhere("$NOTE Mine.")
        assertTrue("the note is pinned", app.notes.get(SyncedEditor.KEY).isPinned)
    }

    @Test
    fun aHalfTypedTagInAStoppedEditorDoesNotUndoAChange() {
        stopWithAHalfTypedTag()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.controller.destroy()
        app.settle()

        assertEquals(TITLE_EDITED, app.serverContent())
    }

    @Test
    fun aHalfTypedTagInAStoppedPaneThatIsRemovedDoesNotUndoAChange() {
        stopWithAHalfTypedTag()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        removePane()
        app.settle()

        assertEquals(TITLE_EDITED, app.serverContent())
        assertEquals(listOf("wor"), app.serverTags())
    }

    @Test
    fun aHalfTypedTagDoesNotUndoAChangeThatIsDatedBeforeTheEditorsCopy() {
        stopWithAHalfTypedTag()

        // A device that was offline sends an edit made an hour ago.
        app.changeNoteElsewhere({
            it.put("content", editTitle(it.getString("content")))
            it.put("modificationDate", it.getLong("modificationDate") - 3600)
        })
        app.waitUntilReceived()
        removePane()
        app.settle()

        assertEquals(TITLE_EDITED, app.serverContent())
        assertEquals(listOf("wor"), app.serverTags())
    }

    @Test
    fun aHalfTypedTagDoesNotUndoATagThatIsDatedBeforeTheEditorsCopy() {
        stopWithAHalfTypedTag()

        // As above, but only the tags differ.
        app.changeNoteElsewhere({
            it.put("tags", JSONArray(listOf("other")))
            it.put("modificationDate", it.getLong("modificationDate") - 3600)
        })
        app.waitUntilReceived()
        removePane()
        app.settle()

        assertEquals(listOf("other", "wor"), app.serverTags())
    }

    /** Leaves the editor stopped, no longer hearing of changes to its note, with a tag in the tag field. */
    private fun stopWithAHalfTypedTag() {
        app.open(NOTE)
        tagInput().requestFocus()
        tagInput().setText("wor")
        app.controller.pause().stop()
        // A save of the open note, here a pin from outside the editor, stops a paused editor hearing of changes.
        val streams = ReflectionHelpers.getField<NoteEditorStreams>(app.pane(), "mNoteEditorStreams")
        app.notes.get(SyncedEditor.KEY).apply { isPinned = true }.save()
        app.waitUntil("the editor stops hearing of changes") { !streams.isCollectingChanges }
        app.settle()
    }

    // As NotesActivity removes a two-pane editor: the tag field loses focus, which adds its tag.
    private fun removePane() {
        app.activity.supportFragmentManager.beginTransaction().remove(app.pane()).commitNowAllowingStateLoss()
        app.idle()
    }

    @Test
    fun aSaveBetweenTheStoreAndTheEditorDoesNotUndoTheChange() {
        app.open(NOTE)

        app.changeElsewhereUpToTheStore(editTitle)
        app.pane().saveNoteNow()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph.")
    }

    @Test
    fun typingSavedBetweenTheStoreAndTheEditorIsKeptWithTheChange() {
        app.open(NOTE)

        app.changeElsewhereUpToTheStore(editTitle)
        app.type(" Mine.")
        app.pane().saveNoteNow()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph. Mine.")
    }

    @Test
    fun conflictingTypingSavedBetweenTheStoreAndTheEditorDoesNotUndoTheChange() {
        app.open(NOTE)

        app.changeElsewhereUpToTheStore(editTitle)
        app.editor().text!!.replace(0, "Title".length, "Heading")
        app.pane().saveNoteNow()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph.")
        assertKeptElsewhere("Heading")
    }

    @Test
    fun leavingBetweenTheStoreAndTheEditorKeepsBoth() {
        app.open(NOTE)

        app.changeElsewhereUpToTheStore(editTitle)
        app.type(" Mine.")
        app.destroy()
        app.settle()

        assertEquals(
            "Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph. Mine.",
            app.serverContent()
        )
    }

    @Test
    fun aReadFromBeforeAChangeThatCannotBeMergedDoesNotBringTheOldTextBack() {
        app.open(TRIP)
        val readBefore = app.notes.get(SyncedEditor.KEY)
        app.type("small ", before = "stove")
        // The update that follows the merge is kept from arriving, so that nothing puts right what the older one shows.
        app.changesToEditor.isHolding = true

        app.changeElsewhereUpToTheMerge { TRIP_WITHOUT_TENT }
        app.finishChangeElsewhere()
        // As an update that was read while the change was still being stored.
        app.pane().onNoteModifiedRemotely(readBefore)
        app.idle()

        assertEquals("in the editor", TRIP_WITHOUT_TENT, app.text())
        app.settle()
        assertEverywhere(TRIP_WITHOUT_TENT)
        assertKeptElsewhere("small stove")
    }

    @Test
    fun aMergeThatIsNeverStoredDoesNotKeepTheTypingFromBeingSaved() {
        app.open(NOTE)
        app.type(" Mine.")
        // As the bucket does for a change it then can't apply: the editor's text goes in, and nothing is stored.
        val note = app.notes.get(SyncedEditor.KEY)
        val merge = thread { app.pane().onBeforeUpdateObject(app.notes, note) }
        app.waitUntil("the editor's text is read") { !merge.isAlive }

        app.pane().saveNoteNow()
        app.type(" More.")
        app.pane().saveNoteNow()
        app.settle()

        assertEverywhere("$NOTE Mine. More.")
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    @Test
    fun aChangeMergedIntoAPausedEditorThatDroppedItsReadGetsNoSecondNote() {
        app.open(NOTE)
        app.controller.pause().stop()
        app.changesToEditor.isHolding = true
        app.controller.restart().resume()
        app.idle()
        app.controller.pause()
        app.settle()
        assertTrue("the read is dropped", ReflectionHelpers.getField<Boolean>(app.pane(), "mIsCheckingStoredNote"))

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.settle()
        app.type(" Mine.")
        app.controller.stop()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph. Mine.")
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    @Test
    fun aHalfTypedTagAfterASpaceIsNotAddedByAChange() {
        app.open(NOTE)
        tagInput().requestFocus()
        tagInput().append(" ")
        tagInput().append("wor")

        // New tags make new chips, and the half-typed tag is set in the field again.
        app.changeNoteElsewhere({ it.put("tags", JSONArray(listOf("office"))) })
        app.waitUntilReceived()
        app.settle()

        assertEquals(listOf("office"), app.serverTags())
        assertEquals("wor", tagInput().text.toString())
    }

    @Test
    fun aStoppedEditorDoesNotWriteAnEarlierChangeOverALaterOne() {
        showAChangeLateInAStoppedEditor {
            app.changeElsewhere(editMiddle)
            app.waitUntilReceived()
        }

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph, changed.\n\nLast paragraph.")
    }

    @Test
    fun aStoppedEditorDoesNotRemoveATagAddedAfterTheChangeItShows() {
        showAChangeLateInAStoppedEditor {
            // As another screen of the app does.
            val note = app.notes.get(SyncedEditor.KEY)
            note.addTag("work")
            note.save()
            app.waitUntil("the tag is stored") { app.notes.get(SyncedEditor.KEY).tags == listOf("work") }
        }

        assertEquals(listOf("work"), app.serverTags())
        assertEverywhere(TITLE_EDITED)
    }

    /**
     * Changes the title elsewhere while the editor is stopped, and runs [meanwhile] once the editor has read the
     * changed note and before it shows it.
     */
    private fun showAChangeLateInAStoppedEditor(meanwhile: () -> Unit) {
        app.open(NOTE)
        app.controller.pause()
        app.idle()
        app.controller.stop()
        app.changesToEditor.isHolding = true
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()

        val read = CountDownLatch(1)
        val show = CountDownLatch(1)
        app.afterNextRead {
            read.countDown()
            show.await(10, TimeUnit.SECONDS)
        }
        app.changesToEditor.release()
        app.waitUntil("the editor has read the change") { read.count == 0L }
        meanwhile()
        show.countDown()
        app.settle()
    }

    @Test
    fun trashPutsTheNoteInTheTrash() {
        app.open(NOTE)

        choose(editorMenu(), R.id.menu_trash)
        app.settle()

        assertTrue("in the trash", app.notes.get(SyncedEditor.KEY).isDeleted)
    }

    @Test
    fun restoreTakesTheNoteOutOfTheTrash() {
        app.open(NOTE)
        trashElsewhere(true)
        app.settle()

        choose(editorMenu(), R.id.menu_trash)
        app.settle()

        assertFalse("in the trash", app.notes.get(SyncedEditor.KEY).isDeleted)
    }

    @Test
    fun trashDoesNotRestoreANoteTrashedElsewhere() {
        app.open(NOTE)
        val menu = editorMenu()
        assertEquals(app.activity.getString(R.string.trash), menu.findItem(R.id.menu_trash).title)
        trashElsewhere(true)

        choose(menu, R.id.menu_trash)
        app.settle()

        assertTrue("in the trash", app.notes.get(SyncedEditor.KEY).isDeleted)
    }

    @Test
    fun restoreDoesNotTrashANoteRestoredElsewhere() {
        app.open(NOTE)
        trashElsewhere(true)
        app.settle()
        val menu = editorMenu()
        assertEquals(app.activity.getString(R.string.restore), menu.findItem(R.id.menu_trash).title)
        trashElsewhere(false)

        choose(menu, R.id.menu_trash)
        app.settle()

        assertFalse("in the trash", app.notes.get(SyncedEditor.KEY).isDeleted)
    }

    @Test
    fun aNoteRestoredElsewhereIsNotOfferedForDeletion() {
        app.open(NOTE)
        trashElsewhere(true)
        app.settle()
        val menu = editorMenu()
        trashElsewhere(false)
        ShadowDialog.reset()

        choose(menu, R.id.menu_delete)
        app.idle()

        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun aNoteStillInTheTrashIsOfferedForDeletion() {
        app.open(NOTE)
        trashElsewhere(true)
        app.settle()
        ShadowDialog.reset()

        choose(editorMenu(), R.id.menu_delete)
        app.idle()

        assertTrue(ShadowDialog.getLatestDialog()?.isShowing == true)
    }

    private fun trashElsewhere(isTrashed: Boolean) {
        app.changeNoteElsewhere({ it.put("deleted", isTrashed) })
        app.waitUntilReceived()
    }

    /** The editor's menu as it is now, which stays as it is when the note changes. */
    private fun editorMenu(): Menu {
        val popup = PopupMenu(app.activity, app.activity.window.decorView)
        popup.menuInflater.inflate(R.menu.note_editor, popup.menu)
        app.pane().prepareEditorMenu(popup.menu, isPreviewMode = false)
        return popup.menu
    }

    private fun choose(menu: Menu, id: Int) {
        app.pane().handleEditorMenuItemSelected(menu.findItem(id))
    }

    private fun boxTicks(): List<Boolean> {
        val text = app.editor().text!!
        val boxes = text.getSpans(0, text.length, CheckableSpan::class.java)
        return boxes.sortedBy(text::getSpanStart).map { it.isChecked }
    }

    private fun tagInput(): TextView = ReflectionHelpers.getField(app.pane(), "mTagInput")

    /** Keeps the bucket from storing what the app saves, until the returned function runs. */
    private fun holdStores(): () -> Unit {
        val pool = ReflectionHelpers.getField<Executor>(app.notes, "mExecutor")
        val held = ArrayList<Runnable>()
        ReflectionHelpers.setField(app.notes, "mExecutor", Executor { held.add(it) })
        return {
            ReflectionHelpers.setField(app.notes, "mExecutor", pool)
            held.forEach(pool::execute)
        }
    }

    private fun assertEverywhere(content: String) {
        assertEquals("on the server", content, app.serverContent())
        assertEquals("in the app", content, app.storedContent())
        assertEquals("in the editor", content, app.text())
    }

    private fun assertKeptElsewhere(text: String) {
        // The new note can still be on its way to the store.
        app.waitUntil("\"$text\" is in another note") { app.otherNotes().any { text in it } }
    }

    private companion object {
        const val NOTE = "Title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph."
        const val TITLE_EDITED = "Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph."
        const val TRIP = "Title\n\nPack the tent and the stove before Friday.\n\nBook the ferry."
        const val TRIP_WITHOUT_TENT = "Title\n\nBook the ferry."
        val editTitle: (String) -> String = { it.replace("Title", "Big title") }
        val editMiddle: (String) -> String = { it.replace("Middle paragraph.", "Middle paragraph, changed.") }

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty("org.bouncycastle.bks.enable_v1")
        }
    }
}
