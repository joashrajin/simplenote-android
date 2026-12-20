package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.database.MatrixCursor
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.CursorAdapter
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.utils.StrUtils
import com.automattic.simplenote.utils.TagsMultiAutoCompleteTextView
import com.automattic.simplenote.viewmodels.NoteEditorViewModel
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.simperium.client.Bucket
import com.simperium.client.Query
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NoteEditorTagInputTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val themedContext = ContextThemeWrapper(app, R.style.Theme_Simplestyle)

    @Test
    fun tagChipLayoutIsNotCheckable() {
        val chip = LayoutInflater.from(themedContext).inflate(R.layout.tag_chip, null) as Chip

        assertFalse(chip.isCheckable)
    }

    @Test
    fun noteEditorTagInputIsLongClickable() {
        val root = LayoutInflater.from(themedContext).inflate(R.layout.fragment_note_editor, null)
        val tagInput = root.findViewById<TagsMultiAutoCompleteTextView>(R.id.tag_input)

        assertTrue(tagInput.isLongClickable)
    }

    @Test
    fun setChipsShowsCloseIconImmediatelyAndRemovesTagOnSingleCloseTap() {
        val fragment = NoteEditorFragment()
        val chipGroup = ChipGroup(themedContext)
        val paddingView = View(themedContext)
        val note = Note("note-1").apply {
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
        ReflectionHelpers.setField(fragment, "mLayoutInflater", LayoutInflater.from(themedContext))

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
    fun tagAutocompleteAdapterFiltersOutCollaboratorEmails() {
        val fragment = NoteEditorFragment()
        val collaboratorsRepository = mock<CollaboratorsRepository>()
        whenever(collaboratorsRepository.isValidCollaborator(any())).thenAnswer { invocation ->
            StrUtils.isEmail(invocation.getArgument<String>(0))
        }
        fragment.collaboratorsRepository = collaboratorsRepository

        val rawCursor = MatrixCursor(arrayOf(Tag.NAME_PROPERTY)).apply {
            listOf("books", "alice@example.com", "work", "bob@example.org").forEach { addRow(arrayOf(it)) }
        }

        val resultCursor = fragment.filterAutocompleteTags(rawCursor)
        val resultNames = buildList {
            while (resultCursor.moveToNext()) {
                add(resultCursor.getString(resultCursor.getColumnIndexOrThrow(Tag.NAME_PROPERTY)))
            }
        }
        resultCursor.close()
        rawCursor.close()

        assertEquals(listOf("books", "work"), resultNames)
    }
}
