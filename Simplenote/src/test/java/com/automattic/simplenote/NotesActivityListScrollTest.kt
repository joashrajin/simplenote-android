package com.automattic.simplenote

import android.content.Context
import android.view.MenuItem
import androidx.appcompat.widget.SearchView
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.simperium.client.Bucket
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityListScrollTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val notes = (0 until 40).map { "note$it" }
    private var listRows = notes
    private var searchRows: (NoteSearchRequest) -> List<String> = { notes }
    private var controller: ActivityController<NotesActivity>? = null

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun search(request: NoteSearchRequest): NoteQueryResult {
                // Only the normal list puts pinned notes first; a typed search does not.
                val isList = request.pinnedFirst && request.filter == NoteFilter.AllNotes
                val keys = if (isList) listRows else searchRows(request)
                return NoteQueryResult.Notes(cursorOf(keys), request.rawSearch)
            }
        }
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext<Context>()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        controller?.destroy()
        ScreenshotDataOverrides.notesRepository = null
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun openingSearchKeepsThePlaceUntilSomethingIsTyped() {
        listRows = listOf("pinned") + notes
        val activity = launchActivity()
        scrollTo(activity, 10)

        val searchView = openSearch(activity)
        awaitList(activity, listRows)
        assertEquals("note9", firstVisible(activity))
        assertFalse(activity.getNoteListFragment().mNotesAdapter.currentList.first().displayConfig.isSearching)

        val before = viewModel(activity).noteList.value
        searchView.setQuery(" ", false)
        val deadline = System.currentTimeMillis() + 5_000
        while (viewModel(activity).noteList.value === before && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ScreenshotHarness.settle()
        }
        assertNotSame(before, viewModel(activity).noteList.value)
        ScreenshotHarness.settle()
        assertEquals("note9", firstVisible(activity))

        searchMenuItem(activity).collapseActionView()
        awaitList(activity, listRows)
        assertEquals("note9", firstVisible(activity))
    }

    @Test
    fun typingASearchAndClosingItShowTheTopOfTheList() {
        listRows = listOf("pinned") + notes
        searchRows = { notes + "pinned" }
        val activity = launchActivity()
        scrollTo(activity, 10)

        openSearch(activity).setQuery("note", false)
        awaitList(activity, notes + "pinned")
        assertEquals("note0", firstVisible(activity))

        scrollTo(activity, 10)
        searchMenuItem(activity).collapseActionView()
        awaitList(activity, listRows)
        assertEquals("pinned", firstVisible(activity))
    }

    @Test
    fun aNewQueryShowsItsFirstMatch() {
        listRows = notes + "home"
        searchRows = { request -> if (request.rawSearch == "milk") listOf("fresh") + notes else notes }
        val activity = launchActivity()
        val searchView = openSearch(activity)
        awaitList(activity, listRows)
        scrollTo(activity, 10)

        searchView.setQuery("milk", false)
        awaitList(activity, listOf("fresh") + notes)

        assertEquals("fresh", firstVisible(activity))
    }

    @Test
    fun aNewScopeShowsItsFirstMatch() {
        listRows = notes + "home"
        searchRows = { request -> if (request.filter == NoteFilter.AllNotes) notes else listOf("tagged") + notes }
        val activity = launchActivity()
        openSearch(activity)
        awaitList(activity, listRows)
        scrollTo(activity, 10)

        viewModel(activity).setSearchScope(NoteFilter.InTag("work"))
        awaitList(activity, listOf("tagged") + notes)

        assertEquals("tagged", firstVisible(activity))
    }

    @Test
    fun comingBackToTheSameSearchKeepsItsPlace() {
        listRows = notes + "home"
        val activity = launchActivity()
        openSearch(activity).setQuery("note", false)
        awaitList(activity, notes)
        scrollTo(activity, 10)

        searchRows = { listOf("synced") + notes }
        controller!!.pause().resume()
        awaitList(activity, listOf("synced") + notes)

        assertEquals("note10", firstVisible(activity))
    }

    private fun launchActivity(): NotesActivity {
        val launched = Robolectric.buildActivity(NotesActivity::class.java).setup()
        controller = launched
        ScreenshotHarness.settle()
        awaitList(launched.get(), listRows)
        return launched.get()
    }

    // The list is read on Dispatchers.IO, which idling the main looper does not wait for.
    private fun awaitList(activity: NotesActivity, keys: List<String>) {
        val adapter = activity.getNoteListFragment().mNotesAdapter
        fun shown() = adapter.currentList.map { it.item.simperiumKey }
        val deadline = System.currentTimeMillis() + 5_000
        while (shown() != keys && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ScreenshotHarness.settle()
        }
        assertEquals(keys, shown())
        ScreenshotHarness.settle()
    }

    private fun openSearch(activity: NotesActivity): SearchView {
        val item = searchMenuItem(activity)
        item.expandActionView()
        ScreenshotHarness.settle()
        return item.actionView as SearchView
    }

    private fun searchMenuItem(activity: NotesActivity): MenuItem =
        NotesActivity::class.java.getDeclaredField("mSearchMenuItem")
            .apply { isAccessible = true }
            .get(activity) as MenuItem

    private fun viewModel(activity: NotesActivity): NoteListViewModel =
        NoteListFragment::class.java.getDeclaredField("mViewModel")
            .apply { isAccessible = true }
            .get(activity.getNoteListFragment()) as NoteListViewModel

    private fun recycler(activity: NotesActivity): RecyclerView =
        activity.getNoteListFragment().requireView().findViewById(android.R.id.list)

    private fun scrollTo(activity: NotesActivity, position: Int) {
        (recycler(activity).layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
        ScreenshotHarness.settle()
    }

    private fun firstVisible(activity: NotesActivity): String {
        val layoutManager = recycler(activity).layoutManager as LinearLayoutManager
        val position = layoutManager.findFirstCompletelyVisibleItemPosition()
        return activity.getNoteListFragment().mNotesAdapter.currentList[position].item.simperiumKey
    }

    private fun cursorOf(keys: List<String>): Bucket.ObjectCursor<Note> {
        val rows = keys.map { key ->
            mock<Note> {
                on { simperiumKey } doReturn key
                on { title } doReturn key
            }
        }
        var position = -1
        return mock {
            on { count } doReturn keys.size
            on { getColumnIndex(any()) } doReturn -1
            on { moveToNext() } doAnswer { ++position < keys.size }
            on { simperiumKey } doAnswer { keys[position] }
            on { getObject() } doAnswer { rows[position] }
        }
    }
}
