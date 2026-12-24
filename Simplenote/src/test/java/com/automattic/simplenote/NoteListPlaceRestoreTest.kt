package com.automattic.simplenote

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.MutableLiveData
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
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.viewmodels.NoteListUpdate
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.simperium.client.Bucket
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.Executor

/** The note list keeps its place when its screen is created again, also in a new process. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteListPlaceRestoreTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val rows = (0 until 40).map { "note$it" }
    private val controllers = mutableListOf<ActivityController<*>>()
    private var gate: CompletableDeferred<Unit>? = null

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun search(request: NoteSearchRequest): NoteQueryResult {
                gate?.await()
                return NoteQueryResult.Notes(cursorOf(rows), request.rawSearch)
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
        controllers.filterNot { it.get().isDestroyed }.forEach { it.destroy() }
        ScreenshotDataOverrides.notesRepository = null
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun theListKeepsItsPlaceInANewProcess() {
        val list = launch(NotesActivity::class.java)
        awaitList(list.get())
        scrollTo(list.get(), 20)
        assertEquals("note20", firstVisible(list.get()))

        val restored = inANewProcess(list)
        awaitList(restored.get())

        assertEquals("note20", firstVisible(restored.get()))
    }

    @Test
    fun theListKeepsItsPlaceWhenRecreated() {
        val list = launch(NotesActivity::class.java)
        awaitList(list.get())
        scrollTo(list.get(), 20)

        list.recreate()
        awaitList(list.get())

        assertEquals("note20", firstVisible(list.get()))
    }

    // A list that comes in parts must not take the saved place while only its first rows are there.
    @Test
    fun aPlaceBelowTheFirstRowsOfAListInPartsIsKept() {
        val list = launch(NotesActivity::class.java)
        awaitList(list.get())
        val items = list.get().getNoteListFragment().mNotesAdapter.currentList.map { it.item }
        val request = viewModel(list.get()).noteList.value!!.request
        scrollTo(list.get(), 20)

        gate = CompletableDeferred()
        val restored = inANewProcess(list)
        post(restored.get(), NoteListUpdate(items.take(15), null, false, request, isPartial = true))
        ScreenshotHarness.settle()
        assertEquals(15, restored.get().getNoteListFragment().mNotesAdapter.itemCount)
        gate!!.complete(Unit)
        awaitList(restored.get())

        assertEquals("note20", firstVisible(restored.get()))
    }

    private fun post(activity: NotesActivity, update: NoteListUpdate) {
        ReflectionHelpers.getField<MutableLiveData<NoteListUpdate>>(viewModel(activity), "_noteList").value = update
    }

    private fun viewModel(activity: NotesActivity): NoteListViewModel =
        ReflectionHelpers.getField(activity.getNoteListFragment(), "mViewModel")

    private fun <A : Activity> launch(activity: Class<A>): ActivityController<A> {
        val controller = Robolectric.buildActivity(activity).setup()
        controllers += controller
        ScreenshotHarness.settle()
        return controller
    }

    /** A new controller has no retained view models, and the parcel lets nothing survive by reference. */
    private fun <A : Activity> inANewProcess(old: ActivityController<A>): ActivityController<A> {
        val state = Bundle()
        val intent = old.get().intent
        old.pause().stop().saveInstanceState(state).destroy()
        val parcel = Parcel.obtain()
        parcel.writeBundle(state)
        parcel.setDataPosition(0)
        val copy = parcel.readBundle(old.get().javaClass.classLoader)!!
        parcel.recycle()
        val restored = Robolectric.buildActivity(old.get().javaClass, intent).setup(copy)
        controllers += restored
        ScreenshotHarness.settle()
        @Suppress("UNCHECKED_CAST")
        return restored as ActivityController<A>
    }

    private fun awaitList(activity: NotesActivity) {
        val adapter = activity.getNoteListFragment().mNotesAdapter
        fun shown() = adapter.currentList.map { it.item.simperiumKey }
        val deadline = System.currentTimeMillis() + 5_000
        while (shown() != rows && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ScreenshotHarness.settle()
        }
        assertEquals(rows, shown())
        ScreenshotHarness.settle()
    }

    private fun recycler(activity: NotesActivity): RecyclerView =
        activity.getNoteListFragment().requireView().findViewById(android.R.id.list)

    private fun scrollTo(activity: NotesActivity, position: Int) {
        (recycler(activity).layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
        ScreenshotHarness.settle()
    }

    private fun firstVisible(activity: NotesActivity): String {
        val position = (recycler(activity).layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition()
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
