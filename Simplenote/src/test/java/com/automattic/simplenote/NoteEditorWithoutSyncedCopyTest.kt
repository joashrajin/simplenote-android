package com.automattic.simplenote

import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.getAllUnstored
import com.automattic.simplenote.models.getNewest
import com.simperium.android.PersistentStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration

/** The editor on a note that has a row and no synced copy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorWithoutSyncedCopyTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun whatIsTypedIsStoredAndSentOnLeaving() {
        openNoteWithoutSyncedCopy()

        app.type(" typed")
        app.destroy()

        app.waitUntil("the text reaches the server") { app.serverContent() == "$NOTE typed" }
        app.waitUntil("the text is stored") { app.storedContent() == "$NOTE typed" }
    }

    @Test
    fun whatIsTypedIsAutosaved() {
        openNoteWithoutSyncedCopy()

        app.type(" typed")
        app.idleFor(Duration.ofSeconds(5))

        app.waitUntil("the text reaches the server") { app.serverContent() == "$NOTE typed" }
    }

    @Test
    fun whatIsTypedOfflineIsSentOnReconnect() {
        openNoteWithoutSyncedCopy()
        app.disconnect()

        app.type(" typed")
        app.destroy()
        app.waitUntil("the text is stored") { app.storedContent() == "$NOTE typed" }
        assertNull(app.serverContent())
        app.reconnect()

        app.waitUntil("the text reaches the server") { app.serverContent() == "$NOTE typed" }
    }

    @Test
    fun aSaveWhileAnotherDevicesDeletionIsBeingStoredDoesNotBringTheNoteBack() {
        app.open(NOTE)
        app.type(" typed")
        val release = app.holdRowDeletes()

        app.deleteElsewhere()
        app.waitWithoutTheMainThread("the synced copy is gone") { !app.notes.containsKey(SyncedEditor.KEY) }
        // Before the editor hears of the deletion, while the row is still there.
        app.destroy()
        release()

        app.settle()
        assertNull(app.serverContent())
        assertNull(app.storedContent())
    }

    @Test
    fun aRowWrittenAgainAfterAnotherDevicesDeletionIsNotSentByTheOpenEditor() {
        app.open(NOTE)
        app.deleteElsewhere()
        app.waitWithoutTheMainThread("the note is deleted") {
            !app.notes.containsKey(SyncedEditor.KEY) && app.storedContent() == null && !hasRow()
        }

        // Before the editor hears of the deletion: a tag writes the row again, and more is typed and saved.
        app.pane().onTagAdded("first")
        app.waitWithoutTheMainThread("the row is written") { hasRow() }
        app.pane().onTagAdded("second")
        app.type(" typed")
        app.pane().saveNoteNow()

        app.settle()
        assertNull(app.serverContent())
        // What was typed goes into a new note, as for any note deleted under its editor.
        assertEquals(listOf("$NOTE typed"), app.otherNotes())
    }

    // updateNote reads the note again only after a merge that was stored.
    @Test
    fun anUpdateDoesNotTakeARowWrittenAfterAnotherDevicesDeletion() {
        app.open(NOTE)
        val held = app.notes.get(SyncedEditor.KEY)
        deleteElsewhereAndSaveLate(held)
        ReflectionHelpers.setField(app.pane(), "mHasStoredMerge", true)

        ReflectionHelpers.callInstanceMethod<Unit>(app.pane(), "updateNote", ClassParameter.from(Note::class.java, held))

        app.settle()
        assertNull(app.serverContent())
    }

    @Test
    fun aRemoteChangeReadAfterTheDeletionIsNotTaken() {
        app.open(NOTE)
        val held = app.notes.get(SyncedEditor.KEY)
        deleteElsewhereAndSaveLate(held)

        // The read for a change that came before the deletion, which finds the row.
        app.pane().onNoteModifiedRemotely(app.notes.getNewest(SyncedEditor.KEY))

        app.settle()
        assertNull(app.serverContent())
    }

    @Test
    fun comingBackToARowThatHasLostItsSyncedCopyClosesTheEditor() {
        app.open(NOTE)
        // As when the editor missed the deletion.
        dropSyncedCopy()

        ReflectionHelpers.callInstanceMethod<Unit>(app.pane(), "showNoteChangedWhileAway")

        app.waitUntil("the editor closes") { app.activity.isFinishing }
    }

    @Test
    fun aRowWrittenAfterAnotherDevicesDeletionIsNotTakenForTheKeptEdits() {
        app.open(NOTE)
        val held = app.notes.get(SyncedEditor.KEY)
        ReflectionHelpers.setField(app.pane(), "mKeptEditsKey", SyncedEditor.KEY)
        assertNotNull(findKeptEdits())

        deleteElsewhereAndSaveLate(held)

        assertNull(findKeptEdits())
    }

    @Test
    fun aMergeDoesNotSaveARowThatHasLostItsSyncedCopy() {
        app.open(NOTE)
        app.changeElsewhereUpToTheStore { "$it and eggs" }
        // As when the bucket couldn't merge, which is when the stored copy is the one saved.
        val merge = ReflectionHelpers.getField<Any>(app.pane(), "mMerge")
        ReflectionHelpers.getField<Note>(merge, "note").isMerged = false
        dropSyncedCopy()

        app.settle()

        // A save of the row would have given it a new synced copy, and sent it as a new note.
        assertFalse(app.notes.containsKey(SyncedEditor.KEY))
    }

    private fun dropSyncedCopy() =
        database().execSQL("DELETE FROM ghosts WHERE bucketName = 'note' AND simperiumKey = '${SyncedEditor.KEY}'")

    private fun findKeptEdits(): Note? = ReflectionHelpers.callInstanceMethod(app.pane(), "findKeptEdits")

    private fun deleteElsewhereAndSaveLate(held: Note) {
        app.deleteElsewhere()
        app.waitWithoutTheMainThread("the note is deleted") {
            !app.notes.containsKey(SyncedEditor.KEY) && !hasRow()
        }
        held.save()
        // Until it is reported, a read gets the queued copy and not the row.
        app.waitWithoutTheMainThread("the row is written") {
            hasRow() && app.notes.getAllUnstored().isEmpty()
        }
    }

    private fun hasRow(): Boolean = database()
        .rawQuery("SELECT 1 FROM objects WHERE bucket = ? AND key = ?", arrayOf("note", SyncedEditor.KEY))
        .use { it.moveToFirst() }

    private fun database(): SQLiteDatabase {
        val guarded = ReflectionHelpers.getField<Any>(app.notes, "mStorage")
        val dataStore = ReflectionHelpers.getField<Any>(guarded, "\$\$delegate_0")
        val store = ReflectionHelpers.getField<PersistentStore>(dataStore, "this\$0")
        return ReflectionHelpers.getField(store, "mDatabase")
    }

    // The row that another device's change brings back after a deletion made here has lost its synced copy.
    private fun openNoteWithoutSyncedCopy() {
        app.openList("synced")
        app.disconnect()
        app.notes.getNewest(SyncedEditor.KEY).delete()
        app.waitUntil("the row is deleted") { app.storedContent() == null }
        app.changeWhileDisconnected { it.put("content", NOTE) }
        app.reconnect()
        app.waitUntil("the deletion is answered") {
            app.serverContent() == null && !app.notes.containsKey(SyncedEditor.KEY)
        }
        app.settle()
        // The list. destroy() closes only one screen, which is the editor's here.
        app.controller.pause().stop().destroy()

        val intent = Intent(app.application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, SyncedEditor.KEY)
        app.controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        app.waitUntil("the editor shows the note") {
            app.text() == NOTE && !ReflectionHelpers.getField<Boolean>(app.pane(), "mIsLoadingNote")
        }
        assertEquals(NOTE, app.text())
    }

    private companion object {
        const val NOTE = "milk"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }
    }
}
