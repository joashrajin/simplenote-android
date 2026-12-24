package com.automattic.simplenote

import android.content.Context
import android.os.Bundle
import android.os.Parcel
import android.widget.EditText
import android.app.Activity
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.utils.PrefUtils
import com.google.android.material.textfield.TextInputLayout
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.listeners.MockCreationListener
import org.mockito.mock.MockCreationSettings
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.Executor

/** Screens that are created again from their saved state in a new process, and by a recreation. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class ListProcessKillTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val rows = (0 until 40).map { "note$it" }
    private val controllers = mutableListOf<ActivityController<*>>()
    private val tag = Tag("recipes").apply { name = "Recipes" }

    // Every injection gets a fresh mock of the tags bucket.
    private val bucketStubber = object : MockCreationListener {
        override fun onMockCreated(mock: Any, settings: MockCreationSettings<*>) {
            if (mock !is Bucket<*>) return
            Mockito.doAnswer { invocation ->
                if (invocation.getArgument<String>(0) == "recipes") tag else throw BucketObjectMissingException()
            }.`when`(mock).getObject(Mockito.anyString())
        }
    }

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun search(request: NoteSearchRequest): NoteQueryResult =
                NoteQueryResult.Notes(cursorOf(rows), request.rawSearch)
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

    @Test
    fun theSelectionSurvivesANewProcess() {
        val list = launch(NotesActivity::class.java)
        awaitList(list.get())
        select(list.get(), 1, 3)

        val restored = inANewProcess(list)
        awaitList(restored.get())

        assertEquals(setOf("note1", "note3"), restored.get().getNoteListFragment().selectedNoteKeys)
    }

    @Test
    fun theSelectionSurvivesARecreation() {
        val list = launch(NotesActivity::class.java)
        awaitList(list.get())
        select(list.get(), 1, 3)

        list.recreate()
        awaitList(list.get())

        assertEquals(setOf("note1", "note3"), list.get().getNoteListFragment().selectedNoteKeys)
    }

    @Test
    fun theTypedTagNameSurvivesANewProcess() = withTags {
        val tags = launch(TagsActivity::class.java)
        TagDialogFragment(tag).show(tags.get().supportFragmentManager, TagDialogFragment.DIALOG_TAG)
        ScreenshotHarness.settle()
        nameField(tags.get()).setText("Soups")
        ScreenshotHarness.settle()
        val dialogs = ShadowDialog.getShownDialogs().size

        val restored = inANewProcess(tags)

        assertEquals("only the rename dialog", 1, ShadowDialog.getShownDialogs().size - dialogs)
        assertEquals("Soups", nameField(restored.get()).text.toString())
    }

    @Test
    fun theTypedNewTagSurvivesANewProcess() = withTags {
        val add = launch(AddTagActivity::class.java)
        add.get().findViewById<EditText>(R.id.tag_input).setText("Soups")
        ScreenshotHarness.settle()

        val restored = inANewProcess(add)

        assertEquals("Soups", restored.get().findViewById<EditText>(R.id.tag_input).text.toString())
    }

    private fun withTags(test: () -> Unit) {
        Mockito.framework().addListener(bucketStubber)
        try {
            test()
        } finally {
            Mockito.framework().removeListener(bucketStubber)
        }
    }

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

    private fun select(activity: NotesActivity, vararg positions: Int) {
        val fragment = activity.getNoteListFragment()
        val items = fragment.mNotesAdapter.currentList.map { it.item }
        positions.forEachIndexed { index, position ->
            if (index == 0) fragment.onNoteLongClick(items[position], position)
            else fragment.onNoteClick(items[position], position)
        }
        ScreenshotHarness.settle()
        assertEquals(positions.map { "note$it" }.toSet(), fragment.selectedNoteKeys)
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

    private fun nameField(activity: TagsActivity): EditText =
        (activity.supportFragmentManager.findFragmentByTag(TagDialogFragment.DIALOG_TAG) as TagDialogFragment)
            .requireDialog().findViewById<TextInputLayout>(R.id.input_tag_name).editText!!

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
