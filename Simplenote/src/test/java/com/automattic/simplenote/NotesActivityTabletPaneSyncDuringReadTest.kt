package com.automattic.simplenote

import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * A note synced from another device while the two-pane editor reads the next note to show. Until that read ends, the
 * fields still hold the note being left, which can be typed in and saved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletPaneSyncDuringReadTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun aChangeSyncedDuringTheReadIsNotOverwrittenWhenTheReadEnds() {
        tapTheOtherNoteAndType()
        syncAChange()

        endTheRead()

        assertBothKept()
    }

    @Test
    fun aChangeSyncedDuringTheReadIsNotOverwrittenWhenTheAppIsLeft() {
        tapTheOtherNoteAndType()
        syncAChange()

        app.controller.pause()

        assertBothKept()
    }

    @Test
    fun aChangeSyncedDuringTheReadIsNotOverwrittenWhenThePaneIsCleared() {
        tapTheOtherNoteAndType()
        syncAChange()

        app.pane().setPlaceholderVisible(true)

        assertBothKept()
    }

    @Test
    fun aChangeBeingMergedWhenTheNextNoteIsTappedIsNotOverwritten() {
        openList()
        val storeTheChange = app.holdStoresOfChanges()
        app.changeElsewhere(editTitle)
        app.waitUntil("the editor's text goes into the change") {
            ReflectionHelpers.getField<Any?>(app.pane(), "mMerge") != null
        }
        tapTheOtherNote()
        app.type(" Mine.")
        storeTheChange()
        app.finishChangeElsewhere()

        endTheRead()

        assertBothKept()
    }

    @Test
    fun typingOnBothSidesOfAChangeSyncedDuringTheReadStaysInTheNote() {
        tapTheOtherNoteAndType()
        syncAChange()
        app.type(" More.")

        endTheRead()

        app.settle()
        assertEquals("on the server", editTitle(NOTE) + " Mine. More.", app.serverContent())
        assertEquals(emptyList<String>(), newNotes())
    }

    @Test
    fun typingDuringTheReadWithNothingSyncedStaysInTheNote() {
        tapTheOtherNoteAndType()

        endTheRead()

        app.settle()
        assertEquals("on the server", "$NOTE Mine.", app.serverContent())
        assertEquals(emptyList<String>(), newNotes())
    }

    @Test
    fun aChangeThePaneMissedIsNotOverwrittenWhenTheReadEnds() {
        tapTheOtherNoteBeforeTheFirstIsCheckedForAMissedChange()

        endTheRead()

        assertTheTypingIsInANewNote()
    }

    @Test
    fun aChangeThePaneMissedIsNotOverwrittenWhenTheAppIsLeft() {
        tapTheOtherNoteBeforeTheFirstIsCheckedForAMissedChange()

        app.controller.pause()

        assertTheTypingIsInANewNote()
    }

    @Test
    fun aChangeThePaneMissedIsNotOverwrittenWhenThePaneIsCleared() {
        tapTheOtherNoteBeforeTheFirstIsCheckedForAMissedChange()

        app.pane().setPlaceholderVisible(true)

        assertTheTypingIsInANewNote()
    }

    @Test
    fun typingInANoteDeletedElsewhereDuringTheReadBecomesOneNewNote() {
        tapTheOtherNoteAndType()
        app.deleteElsewhere()
        app.waitUntilReceived()

        // Saves the typing twice: when the app is left, and when the read ends.
        app.controller.pause()
        endTheRead()

        app.settle()
        assertEquals(null, app.serverContent())
        assertEquals(listOf("$NOTE Mine."), newNotes())
    }

    // Leaving the app stops the pane hearing of changes, and it reads the note again on return. The other note is
    // tapped before that read is delivered, and then only that read is.
    private fun tapTheOtherNoteBeforeTheFirstIsCheckedForAMissedChange() {
        openList()
        app.type(" Before.")
        app.controller.pause()
        app.settle()
        syncAChange()
        app.settle()
        app.changesToEditor.isHolding = true
        app.controller.resume()
        app.idle()
        tapTheOtherNote()
        app.waitUntil("the first note is checked") {
            val isChecked = !ReflectionHelpers.getField<Boolean>(app.pane(), "mIsCheckingStoredNote")
            if (!isChecked) app.changesToEditor.runNextHeld()
            isChecked
        }
        app.type(" Mine.")
    }

    private fun assertTheTypingIsInANewNote() {
        app.settle()
        assertEquals("on the server", editTitle("$NOTE Before."), app.serverContent())
        assertEquals(listOf("$NOTE Before. Mine."), newNotes())
    }

    private fun newNotes() = app.otherNotes().filter { it != OTHER_CONTENT }

    private fun openList() {
        app.openList(NOTE, OTHER to OTHER_CONTENT)
        app.waitUntil("the pane shows the first note") { app.text() == NOTE }
        app.settle()
    }

    // The read of the other note is held, and so is the one that shows the pane a synced change.
    private fun tapTheOtherNote() {
        app.changesToEditor.isHolding = true
        (app.screen as NotesActivity).onNoteSelected(OTHER, null, false, false)
        app.idle()
    }

    private fun tapTheOtherNoteAndType() {
        openList()
        tapTheOtherNote()
        app.type(" Mine.")
    }

    private fun syncAChange() {
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
    }

    // In the order they were asked for, so the note tapped is shown before the pane hears of the change.
    private fun endTheRead() {
        app.changesToEditor.runHeld()
        app.idle()
    }

    private fun assertBothKept() {
        app.settle()
        val expected = editTitle(NOTE) + " Mine."
        assertEquals("on the server", expected, app.serverContent())
        assertEquals("in the app", expected, app.storedContent())
        assertEquals(emptyList<String>(), app.otherNotes().filter { it != OTHER_CONTENT })
        assertEquals("the other note", OTHER_CONTENT, app.serverContent(OTHER))
    }

    private companion object {
        const val NOTE = "Title\n\nFirst paragraph.\n\nLast paragraph."
        const val OTHER = "other-note"
        const val OTHER_CONTENT = "Another note"
        val editTitle: (String) -> String = { it.replace("Title", "Big title") }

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
