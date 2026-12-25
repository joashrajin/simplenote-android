package com.automattic.simplenote

import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.widgets.CheckableSpan
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.simperium.client.Bucket
import dagger.hilt.android.EntryPointAccessors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val SETTLE_MILLIS = 1500L

/**
 * Drives the platform undo and redo through NoteEditorFragment and checks the note it saves. SimplenoteEditTextUndoTest
 * covers these cases and more under Robolectric, through the same ChecklistTyping the fragment's watcher calls; this
 * pins the fragment's own wiring: its watcher, its selection listener and how it loads and saves the note.
 *
 * NoteEditorFragment casts its application to [Simplenote], so this needs the production application. Under the
 * default Hilt runner, which CI uses, every test here is skipped and pins nothing. Run it with the production runner:
 *
 * ```
 * ./gradlew :Simplenote:assembleDebug :Simplenote:assembleDebugAndroidTest -PscreenshotInstrumentation
 * adb install -r -t Simplenote/build/outputs/apk/debug/Simplenote-debug.apk
 * adb install -r -t Simplenote/build/outputs/apk/androidTest/debug/Simplenote-debug-androidTest.apk
 * adb shell am instrument -w -e class com.automattic.simplenote.NoteEditorUndoChecklistTest \
 *     com.automattic.simplenote.debug.test/com.automattic.simplenote.ScreenshotAppRunner
 * ```
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class NoteEditorUndoChecklistTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var scenario: ActivityScenario<NoteEditorActivity>
    private lateinit var notesBucket: Bucket<Note>
    private var note: Note? = null

    @After
    fun closeEditor() {
        if (::scenario.isInitialized) {
            scenario.close()
        }
        note?.delete()
    }

    @Test
    fun undoingEnterAtTheEndOfAChecklistSavesEveryMarker() {
        open("- [ ] milk\n- [x] eggs")
        onEditor { type(it, "\n", at = it.text!!.length) }

        onEditor { it.onTextContextMenuItem(android.R.id.undo) }

        assertSaved("- [ ] milk\n- [x] eggs")
    }

    @Test
    fun redoingEnterAtTheEndOfAChecklistSavesEveryMarker() {
        open("- [ ] milk\n- [x] eggs")
        onEditor { type(it, "\n", at = it.text!!.length) }

        onEditor {
            it.onTextContextMenuItem(android.R.id.undo)
            it.onTextContextMenuItem(android.R.id.redo)
        }

        assertSaved("- [ ] milk\n- [x] eggs\n- [ ] ")
    }

    @Test
    fun controlZAfterEnterSavesEveryMarker() {
        open("- [ ] milk\n- [x] eggs")
        onEditor { type(it, "\n", at = it.text!!.length) }

        onEditor {
            val controlZ = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON)
            it.onKeyShortcut(KeyEvent.KEYCODE_Z, controlZ)
        }

        assertSaved("- [ ] milk\n- [x] eggs")
    }

    @Test
    fun undoAndRedoOfAToolbarChecklistSaveEveryMarker() {
        open("- [x] eggs\nmilk")
        onEditor {
            it.setSelection(it.text!!.length)
            it.insertChecklist()
        }

        onEditor { it.onTextContextMenuItem(android.R.id.undo) }
        assertPlainText("- [x] eggs\nmilk")

        onEditor { it.onTextContextMenuItem(android.R.id.redo) }
        assertSaved("- [x] eggs\n- [ ] milk")
    }

    @Test
    fun undoAndRedoAfterTogglingACheckboxSaveTheToggle() {
        open("- [ ] milk\n- [x] eggs")
        onEditor { type(it, "\n", at = it.text!!.length) }
        onEditor { it.text!!.getSpans(0, 1, CheckableSpan::class.java).single().onClick(it) }
        instrumentation.waitForIdleSync()

        onEditor { it.onTextContextMenuItem(android.R.id.undo) }
        assertPlainText("- [x] milk\n- [x] eggs")

        onEditor { it.onTextContextMenuItem(android.R.id.redo) }
        assertSaved("- [x] milk\n- [x] eggs\n- [ ] ")
    }

    @Test
    fun undoingTheRemovalOfACheckedLineSavesItChecked() {
        open("- [ ] milk\n- [x] eggs\n- [ ] tea")
        onEditor { it.text!!.delete(7, 14) }

        onEditor { it.onTextContextMenuItem(android.R.id.undo) }

        assertSaved("- [ ] milk\n- [x] eggs\n- [ ] tea")
    }

    @Test
    fun undoingEnterInTheMiddleOfALineSavesEveryMarker() {
        open("- [ ] milk\n- [x] eggs\n- [ ] tea")
        onEditor { type(it, "\n", at = 11) }
        assertPlainText("- [ ] milk\n- [x] eg\n- [ ] gs\n- [ ] tea")

        onEditor { it.onTextContextMenuItem(android.R.id.undo) }

        assertSaved("- [ ] milk\n- [x] eggs\n- [ ] tea")
    }

    @Test
    fun undoingBackspacesThroughABoxSavesItsMarker() {
        open("- [x] eggs")
        onEditor {
            it.requestFocus()
            it.setSelection(2)
            val connection = it.onCreateInputConnection(EditorInfo())!!
            repeat(2) { connection.deleteSurroundingText(1, 0) }
        }
        assertPlainText("eggs")

        onEditor { it.onTextContextMenuItem(android.R.id.undo) }

        assertSaved("- [x] eggs")
    }

    @Test
    fun undoingEnterOnAnEmptyItemSavesTheItem() {
        open("- [x] milk\n- [x] ")
        onEditor { type(it, "\n", at = it.text!!.length) }
        assertPlainText("- [x] milk\n")

        onEditor { it.onTextContextMenuItem(android.R.id.undo) }

        assertSaved("- [x] milk\n- [x] ")
    }

    @Test
    fun undoRightAfterOpeningANoteChangesNothing() {
        open("- [ ] milk\n- [x] eggs")

        onEditor { it.onTextContextMenuItem(android.R.id.undo) }

        onEditor { assertEquals("  milk\n  eggs", it.text.toString()) }
        assertSaved("- [ ] milk\n- [x] eggs")
    }

    @Test
    fun toolbarUndoAndRedoPreserveChecklistMarkers() {
        open("- [ ] milk\n- [x] eggs")
        onEditor { type(it, "\n", at = it.text!!.length) }
        assertPlainText("- [ ] milk\n- [x] eggs\n- [ ] ")

        scenario.onActivity { activity ->
            val undoItem = activity.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.menu_undo)
            activity.onOptionsItemSelected(undoItem)
        }
        instrumentation.waitForIdleSync()
        assertPlainText("- [ ] milk\n- [x] eggs")

        scenario.onActivity { activity ->
            val redoItem = activity.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.menu_redo)
            activity.onOptionsItemSelected(redoItem)
        }
        instrumentation.waitForIdleSync()
        assertSaved("- [ ] milk\n- [x] eggs\n- [ ] ")
    }

    private fun open(content: String) {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        assumeTrue("Needs the production Simplenote application (ScreenshotAppRunner)", app is Simplenote)

        notesBucket = EntryPointAccessors.fromApplication(app, AppEntryPoint::class.java).notesBucket()
        val note = notesBucket.newObject("undo-checklist-" + System.nanoTime())
        note.content = content
        note.save()
        this.note = note
        scenario = ActivityScenario.launch(
            Intent(app, NoteEditorActivity::class.java).putExtra(NoteEditorFragment.ARG_ITEM_ID, note.simperiumKey)
        )
        instrumentation.waitForIdleSync()
        SystemClock.sleep(SETTLE_MILLIS)
    }

    private fun onEditor(block: (SimplenoteEditText) -> Unit) {
        scenario.onActivity { block(it.findViewById(R.id.note_content)) }
        instrumentation.waitForIdleSync()
    }

    private fun type(editText: SimplenoteEditText, text: String, at: Int) {
        editText.requestFocus()
        editText.setSelection(at)
        val connection = editText.onCreateInputConnection(EditorInfo())!!
        connection.beginBatchEdit()
        connection.commitText(text, 1)
        connection.endBatchEdit()
    }

    private fun assertPlainText(expected: String) {
        onEditor { assertEquals(expected, it.plainTextContent) }
    }

    private fun assertSaved(expected: String) {
        assertPlainText(expected)
        // Pausing posts the save.
        scenario.moveToState(Lifecycle.State.CREATED)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(SETTLE_MILLIS)
        assertEquals(expected, notesBucket.get(note!!.simperiumKey).content)
    }
}
