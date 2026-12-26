package com.automattic.simplenote

import android.appwidget.AppWidgetManager
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import androidx.lifecycle.Observer
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteSearchDatabase
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.viewmodels.NoteListUpdate
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.simperium.client.User
import dagger.hilt.android.EntryPointAccessors
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A search over more notes than a screen shows, on the app's own database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesActivitySearchPagesTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NotesActivity>
    private val updates = mutableListOf<NoteListUpdate>()
    private val observer = Observer<NoteListUpdate> { updates.add(it) }
    private val keys = List(NOTES) { "note%03d".format(it) }

    @Before
    fun openTheList() {
        // Rows are in the list as soon as they are submitted.
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        // Newest first, so the list shows them in this order.
        keys.forEachIndexed { index, key ->
            val note: Note = application.mBuckets.notes.newObject(key)
            note.content = "Title $index\nA needle among the hay of note $index"
            note.creationDate = Calendar.getInstance().apply { add(Calendar.MINUTE, -index - 1) }
            note.modificationDate = note.creationDate
            note.save()
        }
        waitUntil("the notes are stored") { application.mBuckets.notes.count() == NOTES }
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        viewModel().noteList.observeForever(observer)
        waitUntil("the list") { updates.any { it.items.size == NOTES } }
    }

    @After
    fun close() {
        viewModel().noteList.removeObserver(observer)
        runCatching { controller.pause().stop().destroy() }
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun aSearchShowsItsFirstRowsBeforeAllOfThem() {
        search("needle")

        val delivered = updates.filter { it.searchSnapshot == "needle" }
        assertEquals(listOf(FIRST_ROWS, NOTES), delivered.map { it.items.size })
        assertEquals(keys.take(FIRST_ROWS), delivered.first().items.map { it.simperiumKey })
        assertEquals(keys, delivered.last().items.map { it.simperiumKey })
        assertTrue(delivered.all { update -> update.items.all { it.matchOffsets != null } })
        assertTrue(delivered.first().items.first().matchedContent!!.contains("<match>needle</match>"))
    }

    @Test
    fun aSearchThatIsShownIsNotCutShortWhenItIsReadAgain() {
        search("needle")
        updates.clear()

        viewModel().refreshListForSearch()
        waitUntil("the list again") { updates.any { it.searchSnapshot == "needle" } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertEquals(listOf(NOTES), updates.map { it.items.size }.distinct())
    }

    @Test
    fun aSelectionWaitsForAllOfTheNextSearch() {
        search("needle")
        val adapter = fragment().mNotesAdapter
        val position = adapter.currentList.indexOfFirst { it.item.simperiumKey == keys[100] }
        fragment().onNoteLongClick(adapter.currentList[position].item, position)
        val shownWithFirstRows = mutableListOf<Int>()
        viewModel().noteList.observeForever { update ->
            // The fragment hears of it first. Bulk actions go over its list.
            if (update.isPartial) {
                shownWithFirstRows.add(ReflectionHelpers.getField<List<Any>>(fragment(), "currentItems").size)
            }
        }

        search("need")

        assertEquals(listOf(NOTES), shownWithFirstRows)
        assertEquals(setOf(keys[100]), ReflectionHelpers.getField<Set<String>>(fragment(), "selectedKeys"))
    }

    @Test
    @Config(sdk = [35], qualifiers = "+sw800dp-w1280dp-h800dp-land")
    fun theFirstRowsOfASearchDoNotMoveThePaneOffANoteBelowThem() {
        keys.forEach { key ->
            val note = application.mBuckets.notes.get(key)
            note.isDeleted = true
            note.save()
        }
        waitUntil("the notes are trashed") { keys.all { application.mBuckets.notes.get(it).isDeleted } }
        search("needle") { viewModel().setSearchScope(NoteFilter.Trash) }
        fragment().setNoteSelected(keys[100])

        search("need")

        assertEquals(keys[100], ReflectionHelpers.getField<String>(fragment(), "activatedNoteId"))
    }

    @Test
    @Config(sdk = [35], qualifiers = "+sw800dp-w1280dp-h800dp-land")
    fun trashingTheOpenNoteBelowTheFirstRowsOpensTheNextOne() {
        makeTheSearchLong()
        fragment().setNoteSelected(keys[100])
        searchFirstRows("needle")

        fragment().updateSelectionAfterTrashAction(listOf(keys[100]))

        assertEquals(keys[101], openNote())
    }

    @Test
    @Config(sdk = [35], qualifiers = "+sw800dp-w1280dp-h800dp-land")
    fun removingTheOpenNoteBelowTheFirstRowsOpensTheNextOne() {
        makeTheSearchLong()
        fragment().setNoteSelected(keys[100])
        searchFirstRows("needle")

        val noteToOpen = fragment().beginLocalRemoval(listOf(keys[100]))
        fragment().finishLocalRemoval(noteToOpen)

        assertEquals(keys[101], noteToOpen)
        assertEquals(keys[101], openNote())
    }

    @Test
    @Config(sdk = [35], qualifiers = "+sw800dp-w1280dp-h800dp-land")
    fun trashingARowOnScreenOpensTheOneAfterIt() {
        // In the list from before the search, a note that doesn't match comes after this one.
        val between: Note = application.mBuckets.notes.newObject("between")
        between.content = "Nothing to find"
        between.creationDate = Calendar.getInstance().apply {
            add(Calendar.MINUTE, -4)
            add(Calendar.SECOND, -30)
        }
        between.modificationDate = between.creationDate
        between.save()
        makeTheSearchLong(others = 1)
        assertEquals(listOf(keys[3], "between"), updates.last().items.subList(3, 5).map { it.simperiumKey })
        fragment().setNoteSelected(keys[100])
        searchFirstRows("needle")

        fragment().updateSelectionAfterTrashAction(listOf(keys[3]))

        assertEquals(keys[4], openNote())
    }

    @Test
    fun theFirstRowsReplaceALongListAtOnce() {
        repeat(LONG_LIST) { index ->
            val note: Note = application.mBuckets.notes.newObject("other$index")
            note.content = "Nothing to find"
            note.save()
        }
        waitUntil("the other notes are stored") { application.mBuckets.notes.count() == NOTES + LONG_LIST }
        updates.clear()
        viewModel().refreshList(NoteFilter.AllNotes, false)
        waitUntil("the long list") { updates.any { it.items.size == NOTES + LONG_LIST } }
        val adapter = fragment().mNotesAdapter
        waitUntil("its rows") { adapter.currentList.size == NOTES + LONG_LIST }
        val rowsAfterTheFirst = mutableListOf<Int>()
        viewModel().noteList.observeForever { update ->
            if (update.isPartial) rowsAfterTheFirst.add(adapter.currentList.size)
        }

        search("needle")

        // Not left to a comparison of the two lists, which takes long with thousands of notes.
        assertEquals(listOf(FIRST_ROWS), rowsAfterTheFirst)
    }

    @Test
    fun theRestOfASearchDoesNotMoveAScrolledList() {
        // A long list before the search, and a rest that needs its own comparison or none.
        makeTheSearchLong()
        searchFirstRows("needle")
        val list = fragment().requireView().findViewById<RecyclerView>(android.R.id.list)
        list.scrollBy(0, list.height / 2)
        shadowOf(Looper.getMainLooper()).idle()
        val before = rowsInSight(list)
        assertTrue("Scrolled", list.getChildAdapterPosition(list.getChildAt(0)) > 0)
        var removed = 0
        fragment().mNotesAdapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                removed += itemCount
            }
        })

        waitUntil("the rest") { updates.any { it.searchSnapshot == "needle" && !it.isPartial } }
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(NOTES + LONG_LIST, fragment().mNotesAdapter.itemCount)
        assertEquals(before, rowsInSight(list))
        assertEquals("Rows that gave way", 0, removed)
    }

    // A list widget's update reads the database too, which has one connection: Main must not wait for it.
    @Test
    fun closingASearchWithAListWidgetShowsTheLoadingTextWhileTheListIsRead() {
        EntryPointAccessors.fromApplication(application, AppEntryPoint::class.java).simperium().user.status =
            User.Status.AUTHORIZED
        shadowOf(AppWidgetManager.getInstance(application))
            .createWidget(NoteListWidgetLight::class.java, R.layout.note_list_widget_light_default)
        search("needle")
        val release = holdTheDatabase()
        val started = System.nanoTime()

        ReflectionHelpers.getField<MenuItem>(controller.get(), "mSearchMenuItem").collapseActionView()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))

        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        val screen = fragment().requireView()
        assertTrue("Main waited $waited ms for the database", waited < HELD_MILLIS)
        assertTrue("No loading text", screen.findViewById<View>(R.id.list_loading).isShown)
        updates.clear()
        release.countDown()
        waitUntil("the list") { updates.any { it.items.size == NOTES } }
        // The widget's update runs on another thread, and may not outlast the test.
        RobolectricTestSync.awaitQuiet()
    }

    // As a long list's query does, for as long as this test needs, or long enough to be told apart from a wait.
    private fun holdTheDatabase(): CountDownLatch {
        val repository = ReflectionHelpers.getField<Any>(viewModel(), "notesRepository")
        val statements = ReflectionHelpers.getField<NoteSearchDatabase>(repository, "searchDatabase").statements()
        val database = ReflectionHelpers.getField<SQLiteDatabase>(statements!!, "database")
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        thread {
            database.beginTransaction()
            try {
                held.countDown()
                release.await(HELD_MILLIS, TimeUnit.MILLISECONDS)
            } finally {
                database.endTransaction()
            }
        }
        assertTrue(held.await(20, TimeUnit.SECONDS))
        return release
    }

    // Each row on screen, by the note's title and where it is.
    private fun rowsInSight(list: RecyclerView) = (0 until list.childCount).map { list.getChildAt(it) }
        .map { it.findViewById<TextView>(R.id.note_title).text.toString() to it.top }

    private fun fragment(): NoteListFragment = controller.get().getNoteListFragment()

    private fun viewModel(): NoteListViewModel =
        ReflectionHelpers.getField(fragment(), "mViewModel")

    private fun searchFirstRows(text: String) {
        updates.clear()
        fragment().searchNotes(text, true)
        // The rest of a long search is read after a pause, which this doesn't wait out.
        waitUntil("the first rows") { updates.any { it.isPartial } }
        Thread.sleep(100)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("The rest came too", updates.none { it.searchSnapshot == text && !it.isPartial })
    }

    // Over 500 matches, with the older notes after all the others.
    private fun makeTheSearchLong(others: Int = 0) {
        repeat(LONG_LIST) { index ->
            val note: Note = application.mBuckets.notes.newObject("older$index")
            note.content = "A needle in older note $index"
            note.creationDate = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
            note.modificationDate = note.creationDate
            note.save()
        }
        val total = NOTES + others + LONG_LIST
        waitUntil("the older notes are stored") { application.mBuckets.notes.count() == total }
        updates.clear()
        viewModel().refreshList(NoteFilter.AllNotes, false)
        waitUntil("the list with them") { updates.any { it.items.size == total } }
    }

    // The note the list has selected for the pane, or is about to.
    private fun openNote(): String? = ReflectionHelpers.getField<String?>(fragment(), "pendingSelectedNoteId")
        ?: ReflectionHelpers.getField<String?>(fragment(), "activatedNoteId")

    private fun search(text: String, then: () -> Unit = {}) {
        updates.clear()
        fragment().searchNotes(text, true)
        then()
        waitUntil("every match") {
            updates.lastOrNull()?.let { it.searchSnapshot == text && it.items.size == NOTES && !it.isPartial } == true
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            assertTrue("Never saw $what", System.nanoTime() < deadline)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    companion object {
        private const val NOTES = 120
        private const val FIRST_ROWS = 50
        private const val LONG_LIST = 500
        private const val HELD_MILLIS = 5_000L

        // The Simperium client loads a key store of this old kind for its pinned certificates.
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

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
