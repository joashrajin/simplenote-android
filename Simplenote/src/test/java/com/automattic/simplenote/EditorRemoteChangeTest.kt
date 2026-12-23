package com.automattic.simplenote

import android.view.ViewGroup
import android.view.Window
import android.widget.PopupMenu
import android.widget.TextView
import com.google.android.material.chip.Chip
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.Executor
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
    fun aNoteDeletedForGoodElsewhereKeepsTheTypingAndCloses() {
        app.open(NOTE)
        app.type(" Mine.")

        app.deleteElsewhere()

        app.waitUntil("the editor closes") { app.activity.isFinishing }
        assertKeptElsewhere("Last paragraph. Mine.")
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
    fun pinningDoesNotUndoTextThatIsStoredMeanwhile() {
        app.open(NOTE)
        app.changesToEditor.isHolding = true
        val pin = PopupMenu(app.activity, app.activity.window.decorView).menu.add(0, R.id.menu_pin, 0, "")
        pin.isCheckable = true
        app.type(" Mine.")
        app.activity.onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, pin)
        app.waitUntil("the pin waits to be stored") { app.changesToEditor.heldCount > 0 }

        // The autosave comes due between the pin reading the note and storing it.
        app.afterNextRead { app.pane().saveNoteNow() }
        app.changesToEditor.runHeld()
        app.settle()

        assertEverywhere("$NOTE Mine.")
        assertTrue("the note is pinned", app.notes.get(SyncedEditor.KEY).isPinned)
    }

    @Test
    fun aHalfTypedTagInAStoppedEditorDoesNotUndoAChange() {
        app.open(NOTE)
        tagInput().requestFocus()
        tagInput().setText("wor")
        app.controller.pause().stop()
        // A save of the open note, here a pin from outside the editor, stops a paused editor hearing of changes.
        val streams = ReflectionHelpers.getField<NoteEditorStreams>(app.pane(), "mNoteEditorStreams")
        app.notes.get(SyncedEditor.KEY).apply { isPinned = true }.save()
        app.waitUntil("the editor stops hearing of changes") { !streams.isCollectingChanges }
        app.settle()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.controller.destroy()
        app.settle()

        assertEquals(
            "Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph.",
            app.serverContent()
        )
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
        val others = app.otherNotes()
        assertTrue("\"$text\" is in another note: $others", others.any { text in it })
    }

    private companion object {
        const val NOTE = "Title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph."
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
