package com.automattic.simplenote

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.TagsAdapter
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * Pins which tag a note made from the note list gets: the selected custom tag, whatever its name or
 * length, and no tag for the built-in All Notes, Trash and Untagged Notes views.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteListFragmentAddNoteTagTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val activityControllers = mutableListOf<ActivityController<NotesActivity>>()

    private val createdNotes = mutableListOf<Note>()

    @Before
    fun setUp() {
        createdNotes.clear()
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun createNote(
                content: String,
                key: String?,
                isMarkdownEnabled: Boolean,
                tagString: String?,
            ): Note {
                val note = Note(key ?: "new-note").apply {
                    this.content = content
                    if (isMarkdownEnabled) {
                        this.isMarkdownEnabled = true
                    }
                    if (!tagString.isNullOrEmpty()) {
                        setTagString(tagString)
                    }
                }
                createdNotes += note
                return note
            }
        }
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        // Skip the first-launch welcome flow, which would bounce to the login activity.
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        activityControllers.asReversed().forEach { it.destroy() }
        activityControllers.clear()
        ScreenshotDataOverrides.notesRepository = null
    }

    @Test
    fun newNoteInSingleCharacterTagGetsThatTag() {
        val activity = launchActivity()
        selectTag(activity, customTag(activity, "a"))

        val note = addNote(activity)

        assertEquals(listOf("a"), note.tags)
    }

    @Test
    fun newNoteInCustomTagNamedLikeTrashGetsThatTag() {
        val activity = launchActivity()
        val trashName = activity.getString(R.string.trash)
        selectTag(activity, customTag(activity, trashName))

        val note = addNote(activity)

        assertEquals(listOf(trashName), note.tags)
    }

    @Test
    fun newNoteInBuiltInViewsIsUntagged() {
        val activity = launchActivity()
        val adapter = TagsAdapter(activity)
        val builtInViews = listOf(
            adapter.TagMenuItem(
                TagsAdapter.ALL_NOTES_ID.toLong(), null, activity.getString(R.string.all_notes), NoteFilter.AllNotes
            ),
            adapter.TagMenuItem(
                TagsAdapter.TRASH_ID.toLong(), null, activity.getString(R.string.trash), NoteFilter.Trash
            ),
            adapter.TagMenuItem(
                TagsAdapter.UNTAGGED_NOTES_ID.toLong(),
                null,
                activity.getString(R.string.untagged_notes),
                NoteFilter.Untagged
            )
        )

        for (view in builtInViews) {
            selectTag(activity, view)

            val note = addNote(activity)

            assertEquals(view.name, emptyList<String>(), note.tags)
        }
    }

    private fun launchActivity(): NotesActivity {
        val controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        activityControllers += controller
        ScreenshotHarness.settle()
        return controller.get()
    }

    private fun customTag(activity: NotesActivity, name: String): TagsAdapter.TagMenuItem =
        TagsAdapter(activity).TagMenuItem(CUSTOM_TAG_ID, TagUtils.hashTag(name), name, NoteFilter.InTag(name))

    private fun selectTag(activity: NotesActivity, item: TagsAdapter.TagMenuItem) {
        NotesActivity::class.java.getDeclaredField("mSelectedTag")
            .apply { isAccessible = true }
            .set(activity, item)
    }

    private fun addNote(activity: NotesActivity): Note {
        val fragment = activity.getNoteListFragment()
        val beforeCount = createdNotes.size

        fragment.addNote("Groceries")
        ScreenshotHarness.settle()

        return createdNotes[beforeCount]
    }

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private companion object {
        const val CUSTOM_TAG_ID = 2L
    }
}
