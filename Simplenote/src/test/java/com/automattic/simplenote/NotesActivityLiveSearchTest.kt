package com.automattic.simplenote

import android.content.Context
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotCollaboratorsRepository
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotTagsRepository
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityLiveSearchTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var preferencesRepository: PreferencesRepository

    private val activityControllers = mutableListOf<ActivityController<NotesActivity>>()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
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
    }

    @Test
    fun expandingSearchInTagShowsDismissibleScopeChipAndDynamicHint() {
        val activity = launchActivity()
        selectTag(activity, customTag(activity, "work"))

        val searchMenuItem = searchMenuItem(activity)
        searchMenuItem.expandActionView()
        ScreenshotHarness.settle()

        val searchView = searchMenuItem.actionView as SearchView
        assertEquals("Search in work", searchView.queryHint.toString())

        val fragment = activity.getNoteListFragment()
        val chipStrip = fragment.requireView().findViewById<View>(R.id.search_chip_strip)
        val chipGroup = fragment.requireView().findViewById<ChipGroup>(R.id.search_chip_group)
        assertEquals(View.VISIBLE, chipStrip.visibility)

        val scopeChip = chipGroup.getChildAt(0) as Chip
        assertEquals("In: work", scopeChip.text.toString())
        assertTrue(scopeChip.isCloseIconVisible)
        assertTrue(scopeChip.height >= activity.resources.getDimensionPixelSize(R.dimen.minimum_target))
        // TalkBack reads the chip by its text and the icon by what it removes.
        assertEquals(
            "Remove work filter",
            scopeChip.accessibilityNodeProvider!!.createAccessibilityNodeInfo(1)!!.contentDescription.toString(),
        )

        scopeChip.performCloseIconClick()
        ScreenshotHarness.settle()

        assertEquals(activity.getString(R.string.search_hint), searchView.queryHint.toString())
        assertEquals(NoteFilter.AllNotes, viewModel(fragment).activeSearchFilter)
    }

    @Test
    fun searchingTagAndTextFormatsCleanEmptyButtonAndAttachesTagOnNoteCreation() {
        val activity = launchActivity()
        val searchMenuItem = searchMenuItem(activity)
        searchMenuItem.expandActionView()
        val searchView = searchMenuItem.actionView as SearchView

        searchView.setQuery("tag:work Q4 roadmap", false)
        ScreenshotHarness.settle()

        val fragment = activity.getNoteListFragment()
        val emptyButton = fragment.requireView().findViewById<View>(android.R.id.empty)
            .findViewById<TextView>(R.id.button)
        assertEquals("Create a new note titled \"Q4 roadmap\"", emptyButton.text.toString())

        val note = Note("new-note").apply { setBucket(fragment.notesBucket) }
        whenever(fragment.notesBucket.newObject()).thenReturn(note)

        activity.tagsBucket = bucketWithTags("work")

        activity.createNewNote(emptyButton)

        assertEquals("Q4 roadmap", note.content)
        assertEquals(listOf("work"), note.tags)
    }

    @Test
    fun searchingOnlyTagUsesDefaultEmptyButtonAndAttachesTagOnNoteCreation() {
        val activity = launchActivity()
        val searchMenuItem = searchMenuItem(activity)
        searchMenuItem.expandActionView()
        val searchView = searchMenuItem.actionView as SearchView

        searchView.setQuery("tag:work", false)
        ScreenshotHarness.settle()

        val fragment = activity.getNoteListFragment()
        val emptyButton = fragment.requireView().findViewById<View>(android.R.id.empty)
            .findViewById<TextView>(R.id.button)
        assertEquals(activity.getString(R.string.empty_notes_search_button_default), emptyButton.text.toString())

        val note = Note("tag-only-note").apply { setBucket(fragment.notesBucket) }
        whenever(fragment.notesBucket.newObject()).thenReturn(note)

        activity.tagsBucket = bucketWithTags("work")

        activity.createNewNote(emptyButton)

        assertEquals("", note.content)
        assertEquals(listOf("work"), note.tags)
    }

    @Test
    fun openingMatchingNoteDuringLiveSearchRecordsQueryInRecentSearches() {
        val activity = launchActivity()
        val searchMenuItem = searchMenuItem(activity)
        searchMenuItem.expandActionView()
        val searchView = searchMenuItem.actionView as SearchView

        searchView.setQuery("meeting", false)
        ScreenshotHarness.settle()

        val fragment = activity.getNoteListFragment()
        val recordedRecents = mutableListOf<String>()
        val recordingPrefs = object : PreferencesRepository by preferencesRepository {
            override suspend fun addRecentSearch(query: String, index: Int) {
                recordedRecents.add(query)
            }
        }
        NoteListViewModel::class.java.getDeclaredField("preferencesRepository")
            .apply { isAccessible = true }
            .set(viewModel(fragment), recordingPrefs)

        val item = NoteListItem(
            simperiumKey = "note-1",
            title = "Weekly product meeting",
            contentPreview = "Agenda",
            matchedTitle = null,
            matchedContent = null,
            matchOffsets = null,
            hasMatchColumns = false,
            creationDateMillis = null,
            modificationDateMillis = null,
            isPinned = false,
            isPublished = false,
            hasCollaborators = false,
            isDeleted = false,
            isMarkdownEnabled = false,
            isPreviewEnabled = false,
        )

        fragment.onNoteClick(item, 0)
        ScreenshotHarness.settle()

        assertEquals(listOf("meeting"), recordedRecents)
    }

    @Test
    fun tagChipsStopAtTwentyAndAreLeftAloneWhileTheyDoNotChange() {
        val activity = launchActivity()
        val searchMenuItem = searchMenuItem(activity)
        searchMenuItem.expandActionView()
        ScreenshotHarness.settle()
        val fragment = activity.getNoteListFragment()
        val manyTags = object : TagsRepository by ScreenshotTagsRepository() {
            override suspend fun suggestTags(query: String): List<String> = (1..60).map { "tag$it" }
        }
        NoteListViewModel::class.java.getDeclaredField("tagsRepository")
            .apply { isAccessible = true }
            .set(viewModel(fragment), manyTags)
        val searchView = searchMenuItem.actionView as SearchView
        val chipGroup = fragment.requireView().findViewById<ChipGroup>(R.id.search_chip_group)

        searchView.setQuery("t", false)
        ScreenshotHarness.settle()

        assertEquals(20, chipGroup.childCount)
        val firstChip = chipGroup.getChildAt(0)

        searchView.setQuery("ta", false)
        ScreenshotHarness.settle()

        assertSame(firstChip, chipGroup.getChildAt(0))
    }

    @Test
    fun aNewNoteFromASearchGetsOnlyTagsThereAreAndNoEmails() {
        val activity = launchActivity()
        // "Café" is not in the drawer's list, as a tag just added would not be. The email is a tag left from before
        // the address was shared with.
        activity.tagsBucket = bucketWithTags("Work", "Café", "ann@example.com")
        activity.collaboratorsRepository = object : CollaboratorsRepository by ScreenshotCollaboratorsRepository() {
            override fun isValidCollaborator(collaborator: String): Boolean = collaborator.contains('@')
        }
        val searchMenuItem = searchMenuItem(activity)
        searchMenuItem.expandActionView()
        (searchMenuItem.actionView as SearchView).setQuery("tag:wo tag:work tag:CAFÉ tag:ann@example.com milk", false)
        ScreenshotHarness.settle()

        val fragment = activity.getNoteListFragment()
        val note = Note("new-note").apply { setBucket(fragment.notesBucket) }
        whenever(fragment.notesBucket.newObject()).thenReturn(note)

        activity.createNewNote(fragment.requireView())

        assertEquals("milk", note.content)
        assertEquals(listOf("Work", "Café"), note.tags)
    }

    @Test
    fun aTapOnNewNoteMakesItsOneNoteBeforeReturning() {
        val activity = launchActivity()
        val searchMenuItem = searchMenuItem(activity)
        searchMenuItem.expandActionView()
        (searchMenuItem.actionView as SearchView).setQuery("tag:work milk", false)
        ScreenshotHarness.settle()
        val fragment = activity.getNoteListFragment()
        val bucket = fragment.notesBucket
        val note = Note("new-note").apply { setBucket(bucket) }
        whenever(bucket.newObject()).thenReturn(note)

        activity.tagsBucket = bucketWithTags("work")

        activity.createNewNote(fragment.requireView())

        // Nothing is left over for a second tap, a rotation or the lock screen to get ahead of.
        verify(bucket).newObject()
        assertEquals(NoteEditorActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)

        activityControllers.single().recreate()
        ScreenshotHarness.settle()

        verify(bucket).newObject()
    }

    @Test
    fun aTagNameShowsInTheSearchHintAsItIs() {
        val activity = launchActivity()
        selectTag(activity, customTag(activity, "<b>work</b>"))

        val searchMenuItem = searchMenuItem(activity)
        searchMenuItem.expandActionView()
        ScreenshotHarness.settle()

        assertEquals("Search in <b>work</b>", (searchMenuItem.actionView as SearchView).queryHint.toString())
    }

    private fun launchActivity(): NotesActivity {
        val controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        activityControllers += controller
        ScreenshotHarness.settle()
        return controller.get()
    }

    private fun customTag(activity: NotesActivity, name: String): TagsAdapter.TagMenuItem =
        TagsAdapter(activity).TagMenuItem(2L, TagUtils.hashTag(name), name, NoteFilter.InTag(name))

    private fun bucketWithTags(vararg names: String): Bucket<Tag> {
        val tags = names.map { name -> Tag(TagUtils.hashTag(name)).also { it.name = name } }
            .associateBy { it.simperiumKey }
        return mock {
            on { getObject(any()) } doAnswer { tags[it.getArgument<String>(0)] ?: throw BucketObjectMissingException() }
        }
    }

    private fun selectTag(activity: NotesActivity, item: TagsAdapter.TagMenuItem) {
        NotesActivity::class.java.getDeclaredField("mSelectedTag")
            .apply { isAccessible = true }
            .set(activity, item)
    }

    private fun searchMenuItem(activity: NotesActivity): MenuItem =
        NotesActivity::class.java.getDeclaredField("mSearchMenuItem")
            .apply { isAccessible = true }
            .get(activity) as MenuItem

    private fun viewModel(fragment: NoteListFragment): NoteListViewModel =
        NoteListFragment::class.java.getDeclaredField("mViewModel")
            .apply { isAccessible = true }
            .get(fragment) as NoteListViewModel

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()
}
