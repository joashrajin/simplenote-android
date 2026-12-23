package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.widget.EditText
import androidx.core.view.children
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.simperium.client.Bucket
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.Calendar

/**
 * The Collaborators and Edit Tags screens write a note's tags through their own copy of the note. An editor left
 * open behind them holds the old tags, and adding or removing a tag saves the whole list, so it used to bring a
 * removed collaborator back. The editor's chips leave collaborators out. The production Simplenote application runs,
 * because the editor loads its note from the application's notes bucket. Robolectric's Bouncy Castle refuses version
 * 1 BKS key stores unless told otherwise, and the Simperium client loads one for its pinned certificates when the
 * application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorFragmentTagsChangedElsewhereTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun openNote() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = "Note"
        note.tags = listOf(COLLABORATOR, "work")
        note.modificationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -1) }
        note.save()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntil("the editor shows the tags") { chips() == listOf("work") }
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun aRemovedCollaboratorIsNotBroughtBackByAddingATag() {
        whileAway { it.removeTag(COLLABORATOR) }

        editorFragment().onTagAdded("new")

        waitUntil("the new tag is stored without the collaborator") { storedTags() == listOf("work", "new") }
        assertEquals(listOf("work", "new"), chips())
    }

    @Test
    fun aRemovedCollaboratorStaysRemovedOnANoteDatedByAFastClock() {
        // Another device's clock runs ahead, so the removal below is dated before the copy the editor holds.
        val fastClock = Calendar.getInstance().apply { add(Calendar.MINUTE, 5) }
        val note: Note = ReflectionHelpers.getField(editorFragment(), "mNote")
        note.modificationDate = fastClock
        note.save()
        waitUntil("the date is stored") { storedNote().modificationDateString == note.modificationDateString }

        whileAway { it.removeTag(COLLABORATOR) }
        editorFragment().onTagAdded("new")

        waitUntil("the new tag is stored without the collaborator") { storedTags() == listOf("work", "new") }
    }

    @Test
    fun anAddedCollaboratorIsNotDroppedByRemovingATag() {
        whileAway { it.addTag(OTHER_COLLABORATOR) }

        chip("work").performCloseIconClick()

        waitUntil("the tag is removed and the collaborator kept") {
            storedTags() == listOf(COLLABORATOR, OTHER_COLLABORATOR)
        }
        assertEquals(emptyList<String>(), chips())
    }

    @Test
    fun returningShowsARenamedTagAndKeepsTheTagBeingTyped() {
        tagInput().setText("unfinished")

        // Renaming a tag leaves the note's modification date alone.
        whileAway {
            it.tags = listOf(COLLABORATOR, "office")
            it.save()
        }

        assertEquals(listOf("office"), chips())
        assertEquals("unfinished", tagInput().text.toString())
    }

    @Test
    fun returningShowsARenamedTagThatTheSaveOnPauseAlreadyRead() {
        controller.pause().stop()
        idle()
        val note = storedNote()
        note.tags = listOf(COLLABORATOR, "office")
        note.save()
        waitUntil("the change is stored") { storedTags() == note.tags }
        // The save on pause runs in the background, so it can read the note after the other screen changed it.
        ReflectionHelpers.callInstanceMethod<Unit>(editorFragment(), "saveNote")

        controller.restart().resume()
        idle()

        assertEquals(listOf("office"), chips())
    }

    @Test
    fun returningBeforeTheEditorsOwnTagIsStoredKeepsThatTag() {
        val notes = application.mBuckets.notes
        val beforeTheTag: Note = notes.get(NOTE_KEY)
        editorFragment().onTagAdded("new")
        waitUntil("the tag is stored") { storedTags() == listOf(COLLABORATOR, "work", "new") }
        controller.pause().stop()
        idle()
        controller.restart().resume()
        idle()

        // Simperium stores saves in the background, so a read can still return the copy from before one.
        ReflectionHelpers.callInstanceMethod<Unit>(
            editorFragment(),
            "showStoredNoteChangedWhileAway",
            ClassParameter.from(Note::class.java, beforeTheTag)
        )

        assertEquals(listOf("work", "new"), chips())
    }

    @Test
    fun returningReadsTheNoteOffTheMainThreadAndKeepsAPinSetElsewhere() {
        leaveAndPinElsewhere()
        var readsOnTheMainThread = 0
        val notes: Bucket<Note> = spy(application.mBuckets.notes)
        doAnswer {
            if (Looper.myLooper() == Looper.getMainLooper()) readsOnTheMainThread++
            it.callRealMethod()
        }.whenever(notes).get(NOTE_KEY)
        ReflectionHelpers.setField(editorFragment(), "mNotesBucket", notes)

        controller.restart().resume()
        waitUntil("the editor has the pin") { editorNote().isPinned }

        assertEquals(0, readsOnTheMainThread)
        ReflectionHelpers.getField<EditText>(editorFragment(), "mContentEditText").setText("Typed after returning")
        ReflectionHelpers.callInstanceMethod<Unit>(editorFragment(), "saveNote")
        waitUntil("the typing is stored") { storedNote().content == "Typed after returning" }
        assertTrue(storedNote().isPinned)
    }

    // The read on return runs in the background, so a change can be heard of before its answer arrives.
    @Test
    fun aRenameHeardOfWhileTheNoteIsReadOnReturnIsNotUndone() {
        leaveAndPinElsewhere()
        controller.restart().resume()
        // Long enough for the read to finish. Its answer waits for the main thread, which hasn't run yet.
        Thread.sleep(500)
        val renamed = storedNote()
        renamed.tags = listOf(COLLABORATOR, "office")
        renamed.save()

        editorFragment().onNoteModifiedRemotely(renamed)
        idle()
        Thread.sleep(500)
        idle()

        assertEquals(listOf("office"), chips())
        assertEquals(listOf(COLLABORATOR, "office"), editorNote().tags)
    }

    private fun leaveAndPinElsewhere() {
        controller.pause()
        idle()
        controller.stop()
        val note = storedNote()
        note.isPinned = true
        note.save()
        waitUntil("the pin is stored") { storedNote().isPinned }
    }

    private fun editorNote(): Note = ReflectionHelpers.getField(editorFragment(), "mNote")

    @Test
    fun addingATagKeepsARenameThatFinishedWhileTheEditorWasOpen() {
        renameWorkToOffice()

        editorFragment().onTagAdded("new")

        waitUntil("both tags are stored") { storedTags() == listOf(COLLABORATOR, "office", "new") }
        assertEquals(listOf("office", "new"), chips())
    }

    @Test
    fun leavingTheTagFieldKeepsARenameThatFinishedWhileTheEditorWasOpen() {
        renameWorkToOffice()

        tagInput().setText("new")
        editorFragment().onFocusChange(tagInput(), false)

        waitUntil("both tags are stored") { storedTags() == listOf(COLLABORATOR, "office", "new") }
    }

    @Test
    fun removingATagKeepsARenameThatFinishedWhileTheEditorWasOpen() {
        val note = storedNote()
        note.tags = listOf(COLLABORATOR, "work", "home")
        note.save()
        waitUntil("the second tag is stored") { storedTags() == note.tags }
        controller.pause().resume()
        waitUntil("the editor shows both tags") { chips() == listOf("work", "home") }
        renameWorkToOffice()

        chip("home").performCloseIconClick()

        waitUntil("the tag is removed and the rename kept") { storedTags() == listOf(COLLABORATOR, "office") }
        assertEquals(listOf("office"), chips())
    }

    // As a rename started in Edit Tags does when it reaches the note the editor has open.
    private fun renameWorkToOffice() {
        val note = storedNote()
        note.tags = note.tags.map { if (it == "work") "office" else it }
        note.save()
        waitUntil("the rename is stored") { storedTags() == note.tags }
    }

    // Leaves the editor for another screen that changes the note, and comes back once the change is stored.
    private fun whileAway(change: (Note) -> Unit) {
        controller.pause()
        idle()
        controller.stop()
        val note: Note = application.mBuckets.notes.get(NOTE_KEY)
        change(note)
        waitUntil("the change is stored") { storedTags() == note.tags }
        controller.restart().resume()
        idle()
    }

    private fun storedNote(): Note = application.mBuckets.notes.get(NOTE_KEY)

    private fun storedTags(): List<String> = storedNote().tags

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun tagInput(): EditText = ReflectionHelpers.getField(editorFragment(), "mTagInput")

    private fun chipViews(): List<Chip> {
        val group: ChipGroup? = ReflectionHelpers.getField(editorFragment(), "mTagChips")
        return group?.children?.filterIsInstance<Chip>()?.toList().orEmpty()
    }

    private fun chips(): List<String> = chipViews().map { it.text.toString() }

    private fun chip(tag: String): Chip = chipViews().single { it.text.toString() == tag }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (runCatching(condition).getOrDefault(false)) {
                return
            }
            Thread.sleep(20)
        }
        throw AssertionError("Timed out waiting until $what (stored ${storedTags()}, chips ${chips()})")
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "note-key"
        private const val COLLABORATOR = "friend@example.com"
        private const val OTHER_COLLABORATOR = "other@example.com"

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
