package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.CursorAdapter
import android.widget.MultiAutoCompleteTextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.viewmodels.NoteEditorViewModel
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.simperium.client.Bucket
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.Calendar

/** The editor's tag field. The production Simplenote application runs, for its notes and tags buckets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorTagInputTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>

    @Before
    fun openNote() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        TagUtils.createTagIfMissing(application.mBuckets.tags, "work")
        TagUtils.createTagIfMissing(application.mBuckets.tags, "friend@example.com")
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = "Note"
        note.modificationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -1) }
        note.save()
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntil("the editor shows the note") {
            ReflectionHelpers.getField<Note?>(editorFragment(), "mNote") != null &&
                !ReflectionHelpers.getField<Boolean>(editorFragment(), "mIsLoadingNote")
        }
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun tagChipLayoutIsNotCheckable() {
        val themed = ContextThemeWrapper(application, R.style.Theme_Simplestyle)
        val chip = LayoutInflater.from(themed).inflate(R.layout.tag_chip, null) as Chip

        assertFalse(chip.isCheckable)
    }

    @Test
    fun setChipsShowsCloseIconImmediatelyAndRemovesTagOnSingleCloseTap() {
        val themed = ContextThemeWrapper(application, R.style.Theme_Simplestyle)
        val fragment = NoteEditorFragment()
        val chipGroup = ChipGroup(themed)
        val paddingView = View(themed)
        val note = application.mBuckets.notes.newObject("note-1").apply {
            tags = listOf("books", "work")
        }
        val viewModel = mock<NoteEditorViewModel>()
        val notesBucket = mock<Bucket<Note>>()
        whenever(notesBucket.get(any())).thenReturn(note)

        ReflectionHelpers.setField(fragment, "mTagChips", chipGroup)
        ReflectionHelpers.setField(fragment, "mTagPadding", paddingView)
        ReflectionHelpers.setField(fragment, "mNote", note)
        ReflectionHelpers.setField(fragment, "mNotesBucket", notesBucket)
        ReflectionHelpers.setField(fragment, "viewModel", viewModel)
        ReflectionHelpers.setField(fragment, "mLayoutInflater", LayoutInflater.from(themed))

        ReflectionHelpers.callInstanceMethod<Unit>(
            fragment,
            "setChips",
            ClassParameter.from(List::class.java, listOf("books", "work")),
        )

        assertEquals(2, chipGroup.childCount)
        val firstChip = chipGroup.getChildAt(0) as Chip
        val secondChip = chipGroup.getChildAt(1) as Chip
        assertTrue(firstChip.isCloseIconVisible)
        assertTrue(secondChip.isCloseIconVisible)
        assertFalse(firstChip.isCheckable)

        firstChip.performCloseIconClick()
        verify(viewModel).removeTag("books", note)
    }

    @Test
    fun suggestionsIncludeThePeopleNotesAreSharedWith() {
        waitUntil("both tags are stored") { application.mBuckets.tags.count() == 2 }
        val adapter = tagInput().adapter as CursorAdapter

        adapter.changeCursor(adapter.runQueryOnBackgroundThread(""))

        val names = (0 until adapter.count).map {
            adapter.cursor.moveToPosition(it)
            adapter.convertToString(adapter.cursor).toString()
        }
        assertEquals(listOf("friend@example.com", "work"), names)
    }

    @Test
    fun aTagWithASpaceSaysWhyAndStaysInTheField() {
        tagInput().setText("two words")

        tagInput().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        idle()

        assertEquals(application.getString(R.string.tag_error_spaces), ShadowToast.getTextOfLatestToast())
        assertEquals("two words", tagInput().text.toString())
    }

    @Test
    fun aTooLongTagSaysWhyAndStaysInTheField() {
        val longTag = "a".repeat(300)
        tagInput().setText(longTag)

        editorFragment().onTagAdded(longTag)
        idle()

        assertEquals(application.getString(R.string.tag_error_length), ShadowToast.getTextOfLatestToast())
        assertEquals(longTag, tagInput().text.toString())
    }

    @Test
    fun aLongPressCanPasteIntoTheTagField() = assertTrue(inflatedTagInput().isLongClickable)

    @Test
    @Config(qualifiers = "w960dp-h600dp-large-land")
    fun aLongPressCanPasteIntoTheTagFieldOfATabletInLandscape() = assertTrue(inflatedTagInput().isLongClickable)

    private fun inflatedTagInput(): View {
        val themed: Context = ContextThemeWrapper(application, R.style.Theme_Simplestyle)
        return LayoutInflater.from(themed).inflate(R.layout.fragment_note_editor, null).findViewById(R.id.tag_input)
    }

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun tagInput(): MultiAutoCompleteTextView = ReflectionHelpers.getField(editorFragment(), "mTagInput")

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
        throw AssertionError("Timed out waiting until $what")
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "note-key"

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
