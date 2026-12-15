package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.widget.EditText
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar

/**
 * The two-pane editor keeps its note and text while NotesActivity is in the background, and stops hearing of
 * changes to the note once anything saves. The note can still change meanwhile: an edit syncs from another device,
 * or a home-screen widget opens the note in NoteEditorActivity. The pane's next save on return must not write its
 * old text over the newer note, and the pane must show the newer note. The production Simplenote application
 * runs, because the editor loads its notes from the application's notes bucket. Robolectric's Bouncy Castle
 * refuses version 1 BKS key stores unless told otherwise, and the Simperium client loads one for its pinned
 * certificates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "large-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivityTabletPaneStaleSaveTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>
    private var editorController: ActivityController<NoteEditorActivity>? = null

    @Before
    fun storeNotes() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        saveNote(OPEN_KEY, OPEN_CONTENT, minutesAgo = 1)
        saveNote(OTHER_KEY, OTHER_CONTENT, minutesAgo = 2)
        // Bucket.sync stores in the background, and the list only sees notes once they are stored.
        waitUntil("the notes are stored") {
            application.mBuckets.notes.count() == 2 &&
                storedContent(OPEN_KEY) == OPEN_CONTENT &&
                storedContent(OTHER_KEY) == OTHER_CONTENT
        }
        settle()
    }

    @After
    fun closeNotes() {
        runCatching { editorController?.pause()?.stop()?.destroy() }
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun anEditSyncedWhileAwayIsShownAndNotOverwritten() {
        openNotes()

        awayFromNotes {
            // What a sync from another device leaves in the bucket.
            val note: Note = application.mBuckets.notes.get(OPEN_KEY)
            note.content = NEWER_CONTENT
            note.modificationDate = Calendar.getInstance()
            note.save()
            waitUntil("the newer note is stored") { storedContent(OPEN_KEY) == NEWER_CONTENT }
        }
        runAutosave()

        assertEquals(NEWER_CONTENT, settledStoredContent(OPEN_KEY))
        assertEquals(OPEN_KEY, paneKey())
        assertEquals(NEWER_CONTENT, paneText())
    }

    @Test
    fun aWidgetEditorEditWhileAwayIsShownAndNotOverwritten() {
        openNotes()

        awayFromNotes {
            val widgetEditor = openWidgetEditor(OPEN_KEY)
            widgetEditor.setText(WIDGET_CONTENT)
            // Leaving the widget's editor saves its edit.
            editorController!!.pause().stop().destroy()
            editorController = null
            waitUntil("the widget edit is stored") { storedContent(OPEN_KEY) == WIDGET_CONTENT }
        }
        runAutosave()

        assertEquals(WIDGET_CONTENT, settledStoredContent(OPEN_KEY))
        assertEquals(OPEN_KEY, paneKey())
        assertEquals(WIDGET_CONTENT, paneText())
    }

    @Test
    fun switchingNotesAfterReturningKeepsTheEditMadeWhileAway() {
        openNotes()

        awayFromNotes {
            val note: Note = application.mBuckets.notes.get(OPEN_KEY)
            note.content = NEWER_CONTENT
            note.save()
            waitUntil("the newer note is stored") { storedContent(OPEN_KEY) == NEWER_CONTENT }
        }
        selectInList(OTHER_KEY)

        assertEquals(NEWER_CONTENT, settledStoredContent(OPEN_KEY))
        assertEquals(OTHER_CONTENT, paneText())
    }

    @Test
    fun editsMadeInThePausedPaneAfterAnEditElsewhereBecomeANewNote() {
        openNotes()
        // A paused but visible pane, as in multi-window mode before Android 10, still takes typing.
        controller.pause()
        idle()
        val note: Note = application.mBuckets.notes.get(OPEN_KEY)
        note.content = NEWER_CONTENT
        note.save()
        waitUntil("the newer note is stored") { storedContent(OPEN_KEY) == NEWER_CONTENT }
        settle()

        editor().setText(LOCAL_CONTENT)
        runAutosave()
        waitUntil("the local edit is stored as a new note") { storedNoteKeyWithContent(LOCAL_CONTENT) != null }
        settle()

        assertEquals(NEWER_CONTENT, storedContent(OPEN_KEY))
        assertEquals(3, application.mBuckets.notes.count())
        assertEquals(NEWER_CONTENT, paneText())
        assertEquals(
            application.getString(R.string.note_edits_saved_as_new_note),
            ShadowToast.getTextOfLatestToast()
        )
    }

    private fun openNotes() {
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the pane shows the open note") { paneKey() == OPEN_KEY && paneText() == OPEN_CONTENT }
        settle()
    }

    // NotesActivity goes to the background, the note changes, and NotesActivity comes back.
    private fun awayFromNotes(whileAway: () -> Unit) {
        // The pane's pause save runs before the activity stops, as it does on a device.
        controller.pause()
        idle()
        controller.stop()
        settle()
        whileAway()
        settle()
        controller.restart().resume()
        settle()
    }

    private fun openWidgetEditor(key: String): EditText {
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, key)
            .putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, true)
        val opened = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        editorController = opened
        val fragment = { opened.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single() }
        waitUntil("the widget's editor shows the note") {
            ReflectionHelpers.getField<EditText>(fragment(), "mContentEditText").text.toString() == OPEN_CONTENT
        }
        return ReflectionHelpers.getField(fragment(), "mContentEditText")
    }

    private fun selectInList(key: String) {
        val rows = noteListFragment().mNotesAdapter.currentList
        val position = rows.indexOfFirst { it.item.simperiumKey == key }
        noteListFragment().onNoteClick(rows[position].item, position)
        waitUntil("the pane shows $key") { paneKey() == key }
        settle()
    }

    // The pane's autosave, which typing schedules, runs now.
    private fun runAutosave() {
        ReflectionHelpers.getField<Runnable>(pane(), "mAutoSaveRunnable").run()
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

    private fun editor(): EditText = ReflectionHelpers.getField(pane(), "mContentEditText")

    private fun paneKey(): String? = ReflectionHelpers.getField<Note?>(pane(), "mNote")?.simperiumKey

    private fun paneText(): String = editor().text.toString()

    // Null until the bucket's background store has written the note.
    private fun storedContent(key: String): String? =
        runCatching { application.mBuckets.notes.get(key).content }.getOrNull()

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

    // Lets any pending save run, then lets the bucket's background store finish.
    private fun settledStoredContent(key: String): String? {
        settle()
        return storedContent(key)
    }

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

        throw AssertionError("Timed out waiting until $what")
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val SETTLE_MILLIS = 1_500L
        private const val OPEN_KEY = "tablet-pane-open-note"
        private const val OTHER_KEY = "tablet-pane-other-note"
        private const val OPEN_CONTENT = "Open note"
        private const val OTHER_CONTENT = "Other note"
        private const val NEWER_CONTENT = "Open note, edited on another device"
        private const val WIDGET_CONTENT = "Open note, edited from a widget"
        private const val LOCAL_CONTENT = "Open note, edited in the paused pane"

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
