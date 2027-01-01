package com.automattic.simplenote

import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.text.method.HideReturnsTransformationMethod
import android.view.Menu
import android.view.View
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.TextView
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.automattic.simplenote.compose.LongLineNoteTags
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.LongLines
import com.automattic.simplenote.utils.SharedNoteFile
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.util.Calendar

/**
 * A note with a line too long to lay out opens with its start only, to be read. Nothing done with it may shorten or
 * change the note.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LongLineNoteTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun openingAndLeavingItChangesNothing() {
        app.open(NOTE)

        assertOnlyTheStartIsShown(NOTE)
        app.settle()
        app.controller.pause().stop()
        app.settle()

        assertUnchanged(NOTE)
    }

    @Test
    fun turningTheDeviceAndRebuildingTheEditorChangeNothing() {
        app.open(NOTE)

        RuntimeEnvironment.setQualifiers("+land")
        app.controller.configurationChange(Configuration(app.application.resources.configuration))
        app.settle()
        app.controller.recreate()
        app.waitUntil("the rebuilt editor shows the note") { app.editor().heldText == NOTE }
        app.settle()
        assertOnlyTheStartIsShown(NOTE)
        app.destroy()
        app.settle()

        assertUnchanged(NOTE)
    }

    @Test
    fun comingBackAfterTheProcessDiedChangesNothing() {
        app.open(NOTE)
        val intent = app.screen.intent
        val state = Bundle()
        app.controller.pause().saveInstanceState(state).stop().destroy()

        app.controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup(state)
        app.waitUntil("the rebuilt editor shows the note") { app.editor().heldText == NOTE }
        app.settle()

        assertOnlyTheStartIsShown(NOTE)
        assertUnchanged(NOTE)
    }

    @Test
    fun aNoteWithALineJustShortEnoughIsEditedAsUsual() {
        app.open(EDITABLE_NOTE)
        app.settle()

        assertNull(app.editor().heldText)
        assertEquals(EDITABLE_NOTE, app.editor().text.toString())
        assertUnchanged(EDITABLE_NOTE)

        app.type(" typed")
        app.settle()

        assertEverywhere("$EDITABLE_NOTE typed")
    }

    @Test
    fun aChangeFromElsewhereIsShownAndKept() {
        app.open(NOTE)
        val changed = NOTE.replace("Title", "Elsewhere")

        app.changeElsewhere({ changed })
        app.waitUntilReceived()
        app.settle()

        assertOnlyTheStartIsShown(changed)
        assertEverywhere(changed)
    }

    @Test
    fun aChangeThatMakesAnOpenNoteTooLongKeepsWhatWasTyped() {
        app.open("Title\nshort")
        app.type(" mine", before = "\nshort")

        app.changeElsewhere({ "$it\n$LONG_RUN" })
        app.waitUntilReceived()
        app.settle()

        val expected = "Title mine\nshort\n$LONG_RUN"
        assertOnlyTheStartIsShown(expected)
        assertEverywhere(expected)
    }

    @Test
    fun aNoteWithTwoLinesThatAreTooMuchTogetherOpensToBeRead() {
        val content = "Title\n$NEARLY_A_RUN\n$NEARLY_A_RUN\nlast line"
        app.open(content)
        app.settle()

        assertOnlyTheStartIsShown(content)
        assertUnchanged(content)
    }

    @Test
    fun aSecondLongLineFromElsewhereKeepsWhatWasTyped() {
        app.open("Title\n$NEARLY_A_RUN")
        assertNull(app.editor().heldText)
        app.type(" mine", before = "\n")

        app.changeElsewhere({ "$it\n$NEARLY_A_RUN" })
        app.waitUntilReceived()
        app.settle()

        val expected = "Title mine\n$NEARLY_A_RUN\n$NEARLY_A_RUN"
        assertOnlyTheStartIsShown(expected)
        assertEverywhere(expected)
    }

    @Test
    fun aNoteShortenedElsewhereCanBeTypedInAgain() {
        app.open(NOTE)

        app.changeElsewhere({ "Title\nshort" })
        app.waitUntilReceived()
        app.settle()
        assertIsEdited("Title\nshort")
        app.type(" more")
        app.settle()

        assertEverywhere("Title\nshort more")
    }

    @Test
    fun theViewShownFollowsTheNoteFromLongToShortAndBack() {
        app.open(NOTE)
        assertOnlyTheStartIsShown(NOTE)

        listOf("Title\nshort", NOTE).forEach { next ->
            app.changeElsewhere({ next })
            app.waitUntilReceived()
            app.settle()

            if (next == NOTE) assertOnlyTheStartIsShown(NOTE) else assertIsEdited(next)
        }

        assertEverywhere(NOTE)
    }

    // TextView sets its own text again for some of its settings.
    @Test
    fun theEditorSettingItsOwnTextAgainKeepsTheHeldText() {
        app.open(NOTE)

        app.editor().transformationMethod = HideReturnsTransformationMethod.getInstance()
        app.pane().saveNoteNow()
        app.settle()

        assertOnlyTheStartIsShown(NOTE)
        assertUnchanged(NOTE)
    }

    @Test
    fun tagsPinAndMarkdownAreSavedWithoutTouchingTheText() {
        app.open(NOTE)

        app.pane().onTagAdded("work")
        app.settle()
        choose(R.id.menu_pin)
        app.settle()
        choose(R.id.menu_markdown)
        app.settle()
        app.destroy()
        app.settle()

        val note = app.notes.get(SyncedEditor.KEY)
        assertEquals(listOf("work"), app.serverTags())
        assertTrue(note.isPinned)
        assertTrue(note.isMarkdownEnabled)
        assertEverywhere(NOTE)
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    @Test
    fun checklistsUndoAndFindAreNotOffered() {
        app.open(NOTE)
        val menu = menu()

        assertFalse(menu.findItem(R.id.menu_checklist).isEnabled)
        assertFalse(menu.findItem(R.id.menu_find_in_note).isEnabled)
        assertFalse(menu.findItem(R.id.menu_undo).isEnabled)
        assertFalse(menu.findItem(R.id.menu_redo).isEnabled)
        assertTrue(menu.findItem(R.id.menu_share).isEnabled)
        assertTrue(menu.findItem(R.id.menu_history).isEnabled)
        assertTrue(menu.findItem(R.id.menu_trash).isEnabled)

        // As the keyboard shortcuts do.
        app.pane().insertChecklist()
        app.pane().undo()
        app.pane().redo()
        app.settle()

        assertOnlyTheStartIsShown(NOTE)
        assertUnchanged(NOTE)
    }

    @Test
    fun movingItToTheTrashKeepsItsText() {
        app.open(NOTE)

        choose(R.id.menu_trash)
        app.settle()

        assertEquals(true, app.isTrashedOnServer())
        assertEverywhere(NOTE)
    }

    @Test
    fun aNoteDeletedElsewhereIsNotSavedAgain() {
        app.open(NOTE)

        app.deleteElsewhere()
        app.waitUntilReceived()
        app.settle()

        assertNull(app.serverContent())
        assertEquals(0, app.notes.count())
    }

    @Test
    fun anEmptiedPaneDropsTheNoticeAndLeavesTheNoteAsItWas() {
        app.open(NOTE)

        app.pane().setPlaceholderVisible(true)
        app.settle()

        assertNull(app.editor().heldText)
        assertEquals(View.VISIBLE, view(R.id.note_content_scroll).visibility)
        assertEquals(View.GONE, view(R.id.long_line_note).visibility)
        assertUnchanged(NOTE)
    }

    // With the editor gone, a hardware keyboard's focus goes to the page, which Android would tint all over.
    @Test
    fun thePageTakesTheKeyboardsFocusWithoutBeingTinted() {
        app.open(NOTE)

        assertTrue(view(R.id.note_editor).isFocusable)
        assertFalse(view(R.id.note_editor).defaultFocusHighlightEnabled)
    }

    @Test
    fun searchMatchesAreLeftOut() {
        app.open(NOTE) { putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, "1 0 0 5 1 0 30000 5") }
        app.settle()

        assertOnlyTheStartIsShown(NOTE)
        assertUnchanged(NOTE)
    }

    @Test
    fun aVersionInHistoryIsShownAndCancelChangesNothing() {
        app.open(NOTE)
        val older = NOTE.replace("Title", "Older")
        val sheet = previewVersion(older)

        assertOnlyTheStartIsShown(older)
        HistorySheetRobot(sheet).tapCancel()
        app.settle()

        assertOnlyTheStartIsShown(NOTE)
        assertUnchanged(NOTE)
    }

    @Test
    fun aVersionRestoredFromHistoryIsSavedWhole() {
        app.open(NOTE)
        val older = NOTE.replace("Title", "Older")
        val sheet = previewVersion(older)

        HistorySheetRobot(sheet).tapRestore()
        app.settle()

        assertOnlyTheStartIsShown(older)
        assertEverywhere(older)
    }

    @Test
    fun aShortVersionRestoredFromHistoryCanBeTypedIn() {
        app.open(NOTE)
        val sheet = previewVersion("Title\nshort")

        HistorySheetRobot(sheet).tapRestore()
        app.settle()
        app.type(" again")
        app.settle()

        assertEverywhere("Title\nshort again")
    }

    @Test
    fun aLongVersionPreviewedOverAShortNoteLeavesTheNoteAsItWas() {
        app.open("Title\nshort")
        val sheet = previewVersion(NOTE)

        assertOnlyTheStartIsShown(NOTE)
        HistorySheetRobot(sheet).tapCancel()
        app.settle()

        assertNull(app.editor().heldText)
        assertEquals("Title\nshort", app.editor().text.toString())
        assertEverywhere("Title\nshort")
    }

    @Test
    fun aLongVersionInHistoryLeavesTheFindBarOfAShortNoteOpen() {
        searchShortNote()
        val sheet = previewVersion(NOTE)

        assertOnlyTheStartIsShown(NOTE)
        assertEquals(View.VISIBLE, findBar().visibility)
        HistorySheetRobot(sheet).tapCancel()
        app.settle()

        assertEquals(View.VISIBLE, findBar().visibility)
        assertEquals("1 of 2", findBar().findViewById<TextView>(R.id.find_match_count).text.toString())
    }

    @Test
    fun restoringALongVersionClosesTheFindBar() {
        searchShortNote()
        val sheet = previewVersion(NOTE)

        HistorySheetRobot(sheet).tapRestore()
        app.settle()

        assertEquals(View.GONE, findBar().visibility)
        assertEverywhere(NOTE)
    }

    private fun searchShortNote() {
        app.open("Title\nmilk and more milk")
        app.pane().openInNoteFind()
        findBar().findViewById<EditText>(R.id.find_query_input).setText("milk")
        app.settle()
    }

    private fun findBar(): View = app.screen.findViewById(R.id.search_match_bar)

    @Test
    fun copyPutsTheWholeNoteOnTheClipboard() {
        app.open(NOTE)
        compose.waitForIdle()

        compose.onNodeWithText(app.application.getString(R.string.copy)).performClick()
        app.idle()

        val clipboard = app.application.getSystemService(ClipboardManager::class.java)
        assertEquals(NOTE, clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun theStartIsAllThatIsDrawn() {
        app.open(NOTE)
        compose.waitForIdle()

        compose.onNodeWithTag(LongLineNoteTags.START).assertTextEquals(LongLines.startOf(NOTE))
    }

    @Test
    fun aNoteThatCantBeEditedIsSharedAsAFile() {
        app.open(NOTE)

        share(NOTE)

        val sent = sharedIntent()
        assertNull(sent.getStringExtra(Intent.EXTRA_TEXT))
        val uri = sent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!
        val shared = app.application.contentResolver.openInputStream(uri)!!.use { it.reader().readText() }
        assertEquals(NOTE, shared)
        SharedNoteFile.clear(app.application)
        assertFalse(File(app.application.cacheDir, "shared_notes").exists())
    }

    @Test
    fun aNoteThatCanBeEditedIsSharedAsText() {
        app.open(EDITABLE_NOTE)

        share(EDITABLE_NOTE)

        assertEquals(EDITABLE_NOTE, sharedIntent().getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun theNoticeOffersShareAsTheNoteIsAfterBeingTrashedOrRestoredElsewhere() {
        app.open(NOTE)
        compose.waitForIdle()
        val share = app.application.getString(R.string.share)

        listOf(true, false).forEach { isTrashed ->
            app.controller.pause()
            // As after any save then, a paused editor hears of no more changes.
            app.pane().onNoteSaved(app.notes.get(SyncedEditor.KEY))
            app.changeNoteElsewhere({ it.put("deleted", isTrashed) })
            app.waitUntilReceived()
            app.settle()
            app.controller.resume()
            app.settle()
            compose.waitForIdle()

            val button = compose.onNodeWithText(share)
            if (isTrashed) button.assertDoesNotExist() else button.assertExists()
        }

        assertEverywhere(NOTE)
    }

    private fun share(text: String) = ReflectionHelpers.callInstanceMethod<Unit>(
        app.pane(),
        "showShare",
        ClassParameter.from(String::class.java, text),
    )

    @Suppress("DEPRECATION")
    private fun sharedIntent(): Intent =
        shadowOf(app.screen).nextStartedActivity.getParcelableExtra(Intent.EXTRA_INTENT)!!

    private fun previewVersion(content: String): HistoryBottomSheetDialog {
        val fragment = app.pane()
        val sheet = HistoryBottomSheetDialog()
        sheet.show(fragment.parentFragmentManager, ReflectionHelpers.getField<Note>(fragment, "mNote"))
        app.idle()
        val version = Note(SyncedEditor.KEY).apply {
            this.content = content
            modificationDate = Calendar.getInstance()
        }
        sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(listOf(version)))
        app.idle()
        // The rule holds the sheet's composition until it is waited for.
        compose.waitForIdle()
        HistorySheetRobot(sheet).moveTo(0)
        app.idle()
        compose.waitForIdle()
        return sheet
    }

    private fun menu(): Menu {
        val menu = PopupMenu(app.screen, view(R.id.note_content_scroll)).apply { inflate(R.menu.note_editor) }.menu
        app.pane().prepareEditorMenu(menu, isPreviewMode = false)
        return menu
    }

    private fun choose(itemId: Int) {
        app.pane().handleEditorMenuItemSelected(menu().findItem(itemId))
        app.idle()
    }

    private fun view(id: Int): View = app.pane().requireView().findViewById(id)

    private fun assertOnlyTheStartIsShown(content: String) {
        assertEquals("", app.editor().text.toString())
        assertEquals(content, app.editor().heldText)
        assertEquals(View.GONE, view(R.id.note_content_scroll).visibility)
        assertEquals(View.VISIBLE, view(R.id.long_line_note).visibility)
    }

    private fun assertIsEdited(content: String) {
        assertNull(app.editor().heldText)
        assertEquals(content, app.editor().text.toString())
        assertEquals(View.VISIBLE, view(R.id.note_content_scroll).visibility)
        assertEquals(View.GONE, view(R.id.long_line_note).visibility)
    }

    private fun assertEverywhere(content: String) {
        assertEquals("on the server", content, app.serverContent())
        assertEquals("in the app", content, app.storedContent())
    }

    // And nothing was sent about it: the server has only the change that made it.
    private fun assertUnchanged(content: String) {
        assertEverywhere(content)
        val changes = app.server.await { app.server.account("me").changesOf("note").size }
        assertEquals("changes on the server", 1, changes)
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private val LONG_RUN = "x".repeat(LongLines.MAX_RUN_LENGTH + 1)

        // Short enough to be edited alone, and not with a second one.
        private val NEARLY_A_RUN = "x".repeat(LongLines.MAX_RUN_LENGTH - 1_000)

        // Line ends, spaces and checklists as an editor would not write them, so that a save of its own would show.
        private val NOTE = "Title\r\n- [ ] first  \n  - [X] second\n$LONG_RUN\nlast line \n"

        // Just short enough to be edited, among lines of the usual kind.
        private val EDITABLE_NOTE = "Title\n" + "Buy milk and bread on the way home.\n".repeat(200) +
            "x".repeat(LongLines.MAX_RUN_LENGTH - 1) + "\nlast line"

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
