package com.automattic.simplenote

import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.MutableLiveData
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteListItem
import com.automattic.simplenote.models.Suggestion
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotCollaboratorsRepository
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotTagsRepository
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.automattic.simplenote.viewmodels.SuggestionsUpdate
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.Executor
import javax.inject.Inject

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
    fun aSearchStartedInATagCoversAllNotesAndOffersTheTagAsAChip() {
        val activity = launchActivity()
        selectTag(activity, customTag(activity, "work"))

        val searchView = openSearch(activity)
        val fragment = activity.getNoteListFragment()
        val target = activity.resources.getDimensionPixelSize(R.dimen.minimum_target)

        assertEquals(activity.getString(R.string.search_hint), searchView.queryHint.toString())
        assertEquals(NoteFilter.AllNotes, viewModel(fragment).activeSearchFilter)
        assertEquals("In: work", placeChip(fragment).text.toString())
        assertFalse(placeChip(fragment).isCloseIconVisible)
        assertTrue(placeChip(fragment).height >= target)
        assertTrue(placeChip(fragment).createAccessibilityNodeInfo().isCheckable)
        assertFalse(placeChip(fragment).createAccessibilityNodeInfo().isChecked)

        placeChip(fragment).performClick()
        ScreenshotHarness.settle()

        assertEquals("Search in work", searchView.queryHint.toString())
        assertEquals(NoteFilter.InTag("work"), viewModel(fragment).activeSearchFilter)
        assertTrue(placeChip(fragment).isCloseIconVisible)
        assertTrue(placeChip(fragment).height >= target)
        assertTrue(placeChip(fragment).createAccessibilityNodeInfo().isChecked)
        // TalkBack reads the chip by its text and the icon by what it removes.
        assertEquals(
            "Remove work filter",
            placeChip(fragment).accessibilityNodeProvider!!.createAccessibilityNodeInfo(1)!!
                .contentDescription.toString(),
        )

        placeChip(fragment).performCloseIconClick()
        ScreenshotHarness.settle()

        assertEquals(activity.getString(R.string.search_hint), searchView.queryHint.toString())
        assertEquals(NoteFilter.AllNotes, viewModel(fragment).activeSearchFilter)
        assertFalse(placeChip(fragment).isChecked)
    }

    @Test
    fun untaggedNotesAndTheTrashAreOfferedTooAndASecondTapWidensAgain() {
        val activity = launchActivity()
        val places = listOf(
            NoteFilter.Untagged to activity.getString(R.string.untagged_notes),
            NoteFilter.Trash to activity.getString(R.string.trash),
        )
        for ((place, name) in places) {
            selectTag(activity, TagsAdapter(activity).TagMenuItem(3L, name, name, place))
            openSearch(activity)
            val fragment = activity.getNoteListFragment()
            assertEquals(NoteFilter.AllNotes, viewModel(fragment).activeSearchFilter)
            assertEquals("In: $name", placeChip(fragment).text.toString())

            placeChip(fragment).performClick()
            ScreenshotHarness.settle()
            assertEquals(place, viewModel(fragment).activeSearchFilter)

            placeChip(fragment).performClick()
            ScreenshotHarness.settle()
            assertEquals(NoteFilter.AllNotes, viewModel(fragment).activeSearchFilter)

            placeChip(fragment).performClick()
            searchMenuItem(activity).collapseActionView()
            ScreenshotHarness.settle()
            openSearch(activity)
            assertEquals(NoteFilter.AllNotes, viewModel(fragment).activeSearchFilter)
            searchMenuItem(activity).collapseActionView()
            ScreenshotHarness.settle()
        }
    }

    @Test
    fun aRotationKeepsTheSearchAndItsChosenPlace() {
        val activity = searchNarrowedToATagFor("milk")

        RuntimeEnvironment.setQualifiers("+land")
        activityControllers.single().configurationChange()
        ScreenshotHarness.settle()

        val item = searchMenuItem(activity)
        assertTrue(item.isActionViewExpanded)
        assertEquals("milk", (item.actionView as SearchView).query.toString())
        assertEquals(NoteFilter.InTag("work"), viewModel(activity.getNoteListFragment()).activeSearchFilter)
        assertTrue(placeChip(activity.getNoteListFragment()).isChecked)
    }

    @Test
    fun aRecreationForAThemeChangeClearsTheSearchAndItsPlaceTogether() {
        searchNarrowedToATagFor("milk")
        val controller = activityControllers.single()

        controller.recreate()
        ScreenshotHarness.settle()

        assertNeitherASearchNorANarrowedList(controller.get())
    }

    @Test
    fun aRestoreAfterProcessDeathLeavesNeitherASearchNorItsPlace() {
        searchNarrowedToATagFor("milk")
        val state = Bundle()
        activityControllers.single().pause().stop().saveInstanceState(state).destroy()
        activityControllers.clear()

        // A new process has no view model left over, only the saved state.
        val restored = Robolectric.buildActivity(NotesActivity::class.java).create(state).start()
            .restoreInstanceState(state).postCreate(state).resume().visible()
        activityControllers += restored
        ScreenshotHarness.settle()

        assertNeitherASearchNorANarrowedList(restored.get())
    }

    @Test
    fun theSearchShortcutLeavesAnOpenSearchAsItIs() {
        val activity = launchActivity()
        val searchView = openSearch(activity)
        searchView.setQuery("milk", false)
        ScreenshotHarness.settle()
        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON

        activity.onKeyUp(KeyEvent.KEYCODE_S, KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_S, 0, meta))
        ScreenshotHarness.settle()

        assertEquals("milk", searchView.query.toString())
        assertEquals("milk", activity.getNoteListFragment().searchQuery)
    }

    @Test
    fun openingTheLoginScreenClosesTheSearchAndDropsItsTag() {
        val activity = searchNarrowedToATagFor("milk")

        mockStatic(AuthUtils::class.java).use { authUtils ->
            authUtils.`when`<Any> {
                AuthUtils.logOut(org.mockito.kotlin.any(), org.mockito.kotlin.any())
            }.thenAnswer { invocation ->
                invocation.getArgument<Runnable>(1).run()
                null
            }
            activity.startLoginActivity()
        }
        // As a returning login does.
        activity.invalidateOptionsMenu()
        ScreenshotHarness.settle()

        assertNeitherASearchNorANarrowedList(activity)
    }

    @Test
    fun theKeyboardStaysOnThePlaceChipWhenItIsSwitched() {
        val activity = launchActivity()
        selectTag(activity, customTag(activity, "work"))
        openSearch(activity)
        val fragment = activity.getNoteListFragment()
        // Leaves touch mode, as a key press would.
        assertTrue(placeChip(fragment).requestFocusFromTouch())
        val focused = mutableListOf<View?>()
        fragment.requireView().viewTreeObserver.addOnGlobalFocusChangeListener { _, view -> focused.add(view) }

        for (isNarrowed in listOf(true, false)) {
            val old = placeChip(fragment)
            focused.clear()
            old.performClick()

            assertNotSame(old, placeChip(fragment))
            // Straight to the new chip, by way of nothing else.
            assertEquals(listOf<View?>(placeChip(fragment)), focused)
            ScreenshotHarness.settle()
            assertEquals(isNarrowed, placeChip(fragment).isChecked)
            assertTrue(placeChip(fragment).isFocused)
        }
    }

    @Test
    fun talkBackStaysOnThePlaceChipWhenItOrItsRemoveIconIsActivated() {
        val activity = launchActivity()
        selectTag(activity, customTag(activity, "work"))
        openSearch(activity)
        val fragment = activity.getNoteListFragment()
        shadowOf(activity.getSystemService(AccessibilityManager::class.java)).apply {
            setEnabled(true)
            setTouchExplorationEnabled(true)
        }
        val focus = AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS

        showWindow(activity)

        val offered = placeChip(fragment)
        assertTrue(offered.performAccessibilityAction(focus, null))
        offered.performClick()
        ScreenshotHarness.settle()
        val narrowed = placeChip(fragment)
        assertNotSame(offered, narrowed)
        assertTrue(narrowed.isAccessibilityFocused)

        // Virtual view 1 is the remove icon.
        assertTrue(narrowed.accessibilityNodeProvider!!.performAction(1, focus, null))
        assertFalse(narrowed.isAccessibilityFocused)
        narrowed.performCloseIconClick()
        ScreenshotHarness.settle()

        assertNotSame(narrowed, placeChip(fragment))
        assertFalse(placeChip(fragment).isChecked)
        assertTrue(placeChip(fragment).isAccessibilityFocused)
    }

    // Robolectric leaves this window hidden, and a hidden window drops TalkBack's focus at every traversal.
    private fun showWindow(activity: NotesActivity) {
        val root = ReflectionHelpers.callInstanceMethod<Any>(activity.window.decorView, "getViewRootImpl")
        ReflectionHelpers.callInstanceMethod<Unit>(
            root,
            "handleAppVisibility",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        ScreenshotHarness.settle()
        assertEquals(View.VISIBLE, activity.window.decorView.windowVisibility)
    }

    private fun searchNarrowedToATagFor(query: String): NotesActivity {
        val activity = launchActivity()
        selectTag(activity, customTag(activity, "work"))
        val searchView = openSearch(activity)
        placeChip(activity.getNoteListFragment()).performClick()
        searchView.setQuery(query, false)
        ScreenshotHarness.settle()
        return activity
    }

    private fun assertNeitherASearchNorANarrowedList(activity: NotesActivity) {
        val fragment = activity.getNoteListFragment()
        assertFalse(fragment.isSearching)
        assertFalse(searchMenuItem(activity).isActionViewExpanded)
        assertEquals(NoteFilter.AllNotes, fragment.searchScope)
        assertEquals(View.GONE, fragment.requireView().findViewById<View>(R.id.search_chip_strip).visibility)
    }

    private fun openSearch(activity: NotesActivity): SearchView {
        val item = searchMenuItem(activity)
        item.expandActionView()
        ScreenshotHarness.settle()
        return item.actionView as SearchView
    }

    private fun placeChip(fragment: NoteListFragment): Chip =
        fragment.requireView().findViewById<ChipGroup>(R.id.search_chip_group).getChildAt(0) as Chip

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
    fun aNewNoteFromASearchGetsTheDrawersTagWithTheChipOnOrOff() {
        val activity = launchActivity()
        selectTag(activity, customTag(activity, "work"))
        openSearch(activity).setQuery("milk", false)
        ScreenshotHarness.settle()
        val fragment = activity.getNoteListFragment()
        val notes = listOf("chip-off", "chip-on").map { key -> Note(key).apply { setBucket(fragment.notesBucket) } }
        whenever(fragment.notesBucket.newObject()).thenReturn(notes[0], notes[1])

        activity.createNewNote(fragment.requireView())
        placeChip(fragment).performClick()
        ScreenshotHarness.settle()
        activity.createNewNote(fragment.requireView())

        assertEquals(listOf(listOf("work"), listOf("work")), notes.map { it.tags })
    }

    @Test
    fun tappingATagChipCompletesTheTagAndARecentSearchChipSearchesForIt() {
        val activity = launchActivity()
        val searchView = openSearch(activity)
        val fragment = activity.getNoteListFragment()

        searchView.setQuery("milk tag:wo", false)
        ScreenshotHarness.settle()
        postSuggestions(fragment, Suggestion("work", Suggestion.Type.TAG))
        chipAt(fragment, 0).performClick()
        ScreenshotHarness.settle()

        // The space ends the tag, so what is typed next does not join it.
        assertEquals("milk tag:work ", searchView.query.toString())
        assertEquals("milk tag:work ", fragment.searchQuery)

        postSuggestions(fragment, Suggestion("eggs", Suggestion.Type.HISTORY))
        chipAt(fragment, 0).performClick()
        ScreenshotHarness.settle()

        assertEquals("eggs", searchView.query.toString())
        assertEquals("eggs", fragment.searchQuery)
    }

    @Test
    fun aRenamedTagNarrowsTheSearchUnderItsNewName() {
        val activity = searchNarrowedToATagFor("milk")
        val fragment = activity.getNoteListFragment()
        val renamed = Tag(TagUtils.hashTag("work")).apply { name = "Work" }

        activity.onNavigationTags(listOf(renamed), false)
        ScreenshotHarness.settle()

        assertEquals(NoteFilter.InTag("Work"), fragment.searchScope)
        assertEquals("In: Work", placeChip(fragment).text.toString())
        assertTrue(placeChip(fragment).isChecked)
        assertEquals("Search in Work", (searchMenuItem(activity).actionView as SearchView).queryHint.toString())
    }

    @Test
    fun aDeletedTagWidensTheSearchToAllNotes() {
        val activity = searchNarrowedToATagFor("milk")
        val fragment = activity.getNoteListFragment()

        activity.onNavigationTags(emptyList(), false)
        ScreenshotHarness.settle()

        assertEquals(NoteFilter.AllNotes, fragment.searchScope)
        val group = fragment.requireView().findViewById<ChipGroup>(R.id.search_chip_group)
        assertTrue((0 until group.childCount).none { (group.getChildAt(it) as Chip).text.startsWith("In:") })
        val searchView = searchMenuItem(activity).actionView as SearchView
        assertEquals(activity.getString(R.string.search_hint), searchView.queryHint.toString())
    }

    @Test
    fun aTagDeletedAfterTheSelectionMovedOnStillWidensTheSearch() {
        val activity = searchNarrowedToATagFor("milk")
        // What a link to another note does.
        selectTag(activity, TagsAdapter(activity).getDefaultItem())

        activity.onNavigationTags(emptyList(), false)
        ScreenshotHarness.settle()

        assertEquals(NoteFilter.AllNotes, activity.getNoteListFragment().searchScope)
    }

    @Test
    fun aRightToLeftChipStripShowsItsFirstChipAfterItGrows() {
        RuntimeEnvironment.setQualifiers("+ldrtl")
        val activity = launchActivity()
        openSearch(activity)
        val fragment = activity.getNoteListFragment()
        val scroll = fragment.requireView().findViewById<HorizontalScrollView>(R.id.search_chip_scroll)
        val group = fragment.requireView().findViewById<ChipGroup>(R.id.search_chip_group)

        postSuggestions(fragment, Suggestion("a", Suggestion.Type.HISTORY))
        assertTrue(group.width <= scroll.width)

        val many = (1..8).map { Suggestion("a longer recent search $it", Suggestion.Type.HISTORY) }
        postSuggestions(fragment, *many.toTypedArray())

        assertEquals(View.LAYOUT_DIRECTION_RTL, group.layoutDirection)
        assertTrue(group.width > scroll.width)
        assertEquals(group.width - scroll.width, scroll.scrollX)
    }

    private fun chipAt(fragment: NoteListFragment, index: Int): Chip =
        fragment.requireView().findViewById<ChipGroup>(R.id.search_chip_group).getChildAt(index) as Chip

    private fun postSuggestions(fragment: NoteListFragment, vararg suggestions: Suggestion) {
        val field = NoteListViewModel::class.java.getDeclaredField("_suggestions").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val liveData = field.get(viewModel(fragment)) as MutableLiveData<SuggestionsUpdate>
        liveData.value = SuggestionsUpdate(suggestions.toList(), false)
        ScreenshotHarness.settle()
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

        val searchView = openSearch(activity)
        placeChip(activity.getNoteListFragment()).performClick()
        ScreenshotHarness.settle()

        assertEquals("Search in <b>work</b>", searchView.queryHint.toString())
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
