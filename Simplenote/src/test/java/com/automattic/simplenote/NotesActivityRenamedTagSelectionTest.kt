package com.automattic.simplenote

import android.os.Looper
import android.view.Menu
import android.view.View
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumTagsRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotCollaboratorsRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.usecases.GetTagsUseCase
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.google.android.material.navigation.NavigationView
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.Executor

/** The tag shown in the note list stays selected when it is renamed, which gives it a new key. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityRenamedTagSelectionTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var controller: ActivityController<NotesActivity>
    private lateinit var activity: NotesActivity
    private val tagsBucket = mock<Bucket<Tag>>()
    // Holds every read of the list back until it completes.
    private var gate: CompletableDeferred<Unit>? = null
    private val repository = SimperiumTagsRepository(tagsBucket, NotesBucketFixture().bucket, Dispatchers.Unconfined)

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun search(request: NoteSearchRequest): NoteQueryResult {
                gate?.await()
                // Every list but that of "work" has a note.
                return NoteQueryResult.Notes(cursorOf(request.filter != NoteFilter.InTag("work")), null)
            }
        }
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        ScreenshotHarness.settle()
        activity = controller.get()
        activity.getTagsUseCase = GetTagsUseCase(repository, ScreenshotCollaboratorsRepository())
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        controller.destroy()
        ScreenshotDataOverrides.notesRepository = null
    }

    // The tag merged away had no notes on screen, which says nothing about the one it went into.
    @Test
    fun anEmptyTagMergedIntoAnotherDoesNotSayThatThatOneIsEmptyWhileItIsRead() {
        show("work", "zoo")
        select("work")
        val fragment = activity.getNoteListFragment().requireView()
        val empty = fragment.findViewById<View>(android.R.id.empty)
        val deadline = System.currentTimeMillis() + 5_000
        while (!empty.isShown && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ScreenshotHarness.settle()
        }
        assertTrue(empty.isShown)
        gate = CompletableDeferred()

        rename("work", "zoo", isTaken = true)
        show("zoo", isInitial = false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertSelected("zoo")
        assertFalse(empty.isShown)
        assertTrue(fragment.findViewById<View>(R.id.list_loading).isShown)
    }

    @Test
    fun aRenameNotSeenToItsEndDoesNotLeaveAnotherTagsRowsUnderTheNewName() {
        show("home", "work", "zoo")
        select("zoo")
        gate = CompletableDeferred()
        rename("zoo", "job")
        show("home", "job", "work", isInitial = false)
        gate!!.complete(Unit)
        gate = null
        select("home")
        ScreenshotHarness.settle()
        gate = CompletableDeferred()

        select("job")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertTrue(activity.getNoteListFragment().requireView().findViewById<View>(R.id.list_loading).isShown)
    }

    @Test
    fun aTagRenamedAgainBeforeItsListIsReadKeepsItsRows() {
        show("home", "zoo")
        select("zoo")
        gate = CompletableDeferred()

        rename("zoo", "job")
        show("home", "job", isInitial = false)
        rename("job", "task")
        show("home", "task", isInitial = false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertSelected("task")
        assertFalse(activity.getNoteListFragment().requireView().findViewById<View>(R.id.list_loading).isShown)
    }

    @Test
    fun aRenamedTagStaysSelectedWhereItWasInACustomOrder() {
        show("home", "work", "zoo")
        select("work")

        rename("work", "job")
        show("home", "job", "zoo")

        assertSelected("job")
    }

    @Test
    fun aRenamedTagStaysSelectedWhereTheAlphabetPutsIt() {
        show("home", "work", "zoo")
        select("work")

        rename("work", "apple")
        show("apple", "home", "zoo")

        assertSelected("apple")
    }

    @Test
    fun aTagMergedIntoAnotherLeavesThatOneSelected() {
        show("work", "zoo")
        select("work")

        rename("work", "zoo", isTaken = true)
        show("zoo")

        assertSelected("zoo")
    }

    @Test
    fun aTagMergedIntoOneWhoseKeyIsNotItsNameLeavesThatOneSelected() {
        val drifted = tag("work").apply { name = "job" }
        show("home", "zoo")
        select("home")

        doReturn(drifted).whenever(tagsBucket).getObject(TagUtils.hashTag("work"))
        assertTrue(runBlocking { repository.renameTag("work", tag("home")) })
        activity.onNavigationTags(listOf(drifted, tag("zoo")), true)
        ScreenshotHarness.settle()

        assertSelected("job")
    }

    @Test
    fun aTagRenamedTwiceWhileTheListWasAwayStaysSelected() {
        show("work", "zoo")
        select("work")

        rename("work", "job")
        rename("job", "task")
        show("task", "zoo")

        assertSelected("task")
    }

    @Test
    fun aTagStaysSelectedWhenAnotherTakesANameItHadOnTheWay() {
        show("home", "work", "zoo")
        select("work")

        rename("work", "job")
        rename("job", "task")
        rename("home", "job")
        show("job", "task", "zoo")

        assertSelected("task")
    }

    @Test
    fun aRenameThatFinishesWithTheListOnScreenFiltersByTheNewName() {
        show("work", "zoo")
        select("work")

        rename("work", "job")
        show("job", "zoo", isInitial = false)

        assertSelected("job")
    }

    @Test
    fun aTagMadeAgainUnderTheOldNameIsNotFollowedToTheNewOne() {
        show("work", "zoo")
        rename("work", "job")
        val listener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>()
        verify(tagsBucket).addOnSaveObjectListener(listener.capture())
        listener.firstValue.onSaveObject(tagsBucket, tag("work"))
        show("job", "work", "zoo")
        select("work")

        show("job", "zoo")

        assertSelected(activity.getString(R.string.all_notes))
    }

    @Test
    fun aTagSyncedAgainUnderTheOldNameIsNotFollowedToTheNewOne() {
        show("work", "zoo")
        rename("work", "job")
        val listener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>()
        verify(tagsBucket).addOnNetworkChangeListener(listener.capture())
        listener.firstValue.onNetworkChange(tagsBucket, Bucket.ChangeType.INSERT, TagUtils.hashTag("work"))
        show("job", "work", "zoo")
        select("work")

        show("job", "zoo")

        assertSelected(activity.getString(R.string.all_notes))
    }

    @Test
    fun aTagRenamedBackAndThenDeletedFallsBackToAllNotes() {
        show("work", "zoo")
        select("work")

        rename("work", "job")
        rename("job", "work")
        show("zoo")

        assertSelected(activity.getString(R.string.all_notes))
    }

    private fun cursorOf(hasNote: Boolean): Bucket.ObjectCursor<Note> {
        val note = mock<Note> {
            on { simperiumKey } doReturn "note"
            on { title } doReturn "note"
        }
        var position = -1
        return mock {
            on { count } doReturn if (hasNote) 1 else 0
            on { getColumnIndex(any()) } doReturn -1
            on { moveToNext() } doAnswer { ++position == 0 && hasNote }
            on { simperiumKey } doReturn "note"
            on { getObject() } doReturn note
        }
    }

    private fun tag(name: String) = Tag(TagUtils.hashTag(name)).apply {
        this.name = name
        setBucket(tagsBucket)
    }

    private fun show(vararg names: String, isInitial: Boolean = true) {
        activity.onNavigationTags(names.map(::tag), isInitial)
        ScreenshotHarness.settle()
    }

    // Stubbed with doReturn and doThrow: a name renamed away can be taken again, and the mock still throws for it.
    private fun rename(from: String, to: String, isTaken: Boolean = false) {
        val hash = TagUtils.hashTag(to)
        if (isTaken) {
            doReturn(tag(to)).whenever(tagsBucket).getObject(hash)
        } else {
            doThrow(BucketObjectMissingException()).whenever(tagsBucket).getObject(hash)
            doReturn(mock<Tag>()).whenever(tagsBucket).newObject(hash)
        }
        assertTrue(runBlocking { repository.renameTag(to, tag(from)) })
    }

    private fun menu(): Menu = activity.findViewById<NavigationView>(R.id.navigation_view).menu

    private fun select(name: String) {
        val position = (0 until menu().size()).map(menu()::getItem).first { it.title == name }.itemId
        assertTrue(menu().performIdentifierAction(position, 0))
        ScreenshotHarness.settle()
        // A test that holds the reads back gets no rows.
        if (gate == null) awaitRows(name)
        assertSelected(name)
    }

    // They are read off the main thread.
    private fun awaitRows(tag: String) {
        val viewModel = ReflectionHelpers.getField<NoteListViewModel>(activity.getNoteListFragment(), "mViewModel")
        val deadline = System.currentTimeMillis() + 10_000
        while (viewModel.noteList.value?.request?.filter != NoteFilter.InTag(tag)) {
            assertTrue("Timed out waiting for the rows of $tag", System.currentTimeMillis() < deadline)
            Thread.sleep(10)
            ScreenshotHarness.settle()
        }
    }

    private fun assertSelected(name: String) {
        assertEquals(name, activity.supportActionBar!!.title.toString())
        val checked = (0 until menu().size()).map(menu()::getItem).single { it.isChecked }
        assertEquals(name, checked.title.toString())
        val isAllNotes = name == activity.getString(R.string.all_notes)
        assertEquals(if (isAllNotes) NoteFilter.AllNotes else NoteFilter.InTag(name), activity.selectedTag.getFilter())
        if (isAllNotes) {
            assertEquals(TagsAdapter.ALL_NOTES_ID, checked.itemId)
        }
    }
}
