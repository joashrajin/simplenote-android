package com.automattic.simplenote

import android.content.Context
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.screenshottest.ScreenshotPreferencesRepository
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.PrefUtils
import com.google.android.material.chip.Chip
import com.simperium.client.Bucket
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/** The note list stays at its top, with more notes than fit on the screen, and keeps its place once scrolled. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityListTopTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val notes = (0 until 50).map { "note$it" }

    @Volatile
    private var rows = notes

    @Volatile
    private var trashRows = notes.drop(20)

    @Volatile
    private var tagRows = notes.drop(10)

    @Volatile
    private var sort = SortOrder.MODIFIED_DESC
    // Holds every read back until it completes.
    private var gate: CompletableDeferred<Unit>? = null
    private val reads = AtomicInteger()
    private val diffs = HoldableExecutor()
    private lateinit var controller: ActivityController<NotesActivity>

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(diffs)
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun search(request: NoteSearchRequest): NoteQueryResult {
                reads.incrementAndGet()
                gate?.await()
                val keys = when {
                    !request.rawSearch.isNullOrBlank() -> rows.filter { request.rawSearch.orEmpty() in it }
                    request.filter == NoteFilter.Trash -> trashRows
                    request.filter is NoteFilter.InTag -> tagRows
                    request.sort == SortOrder.CONTENT_ASC -> rows.reversed()
                    else -> rows
                }
                return NoteQueryResult.Notes(cursorOf(keys), request.rawSearch)
            }
        }
        ScreenshotDataOverrides.preferencesRepository =
            object : PreferencesRepository by ScreenshotPreferencesRepository() {
                override suspend fun sortOrder(): SortOrder = sort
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
        ShadowChoreographer.reset()
        if (::controller.isInitialized) controller.destroy()
        ScreenshotDataOverrides.notesRepository = null
        ScreenshotDataOverrides.preferencesRepository = null
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun aListThatTakesAWhileToReadShowsThatItIsLoading() {
        val reading = CompletableDeferred<Unit>()
        gate = reading
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()

        // Not for a list that is read at once.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertFalse(isLoadingShown())

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertTrue(isLoadingShown())
        assertFalse(fragment().requireView().findViewById<View>(android.R.id.empty).isShown)

        reading.complete(Unit)
        await(notes)
        assertFalse(isLoadingShown())
    }

    // The drawer's tags arrive after the screen resumes, and have it ask for the list again.
    @Test
    fun theListBeingReadAsTheScreenResumesIsNotGivenUpForAnotherReadOfIt() {
        val reading = CompletableDeferred<Unit>()
        gate = reading
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        settleFor(1_000)

        reading.complete(Unit)
        await(notes)

        assertEquals(1, reads.get())
    }

    // As coming back from Settings does.
    @Test
    fun aNewSortOrderChosenOnAnotherScreenIsReadOnce() {
        launch()
        controller.pause().stop()
        sort = SortOrder.CONTENT_ASC
        reads.set(0)

        controller.restart().start().resume()
        settleFor(1_000)
        await(notes.reversed())

        assertEquals(1, reads.get())
        assertEquals(notes.last(), firstVisible())
    }

    @Test
    fun anEmptyListStopsLoadingAndSaysThatItIsEmpty() {
        val reading = CompletableDeferred<Unit>()
        gate = reading
        rows = emptyList()
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        reading.complete(Unit)
        // The list is read on Dispatchers.IO, which idling the main looper does not wait for.
        val deadline = System.currentTimeMillis() + 5_000
        while (isLoadingShown() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ScreenshotHarness.settle()
        }

        assertFalse(isLoadingShown())
        assertTrue(fragment().requireView().findViewById<View>(android.R.id.empty).isShown)
    }

    @Test
    fun anEmptyListLeftBehindDoesNotSayThatTheNextOneIsEmpty() {
        trashRows = emptyList()
        launch()
        activity().selectTrashTag()
        await(trashRows)
        assertTrue(fragment().requireView().findViewById<View>(android.R.id.empty).isShown)
        val reading = CompletableDeferred<Unit>()
        gate = reading

        activity().selectDefaultTag()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertFalse(fragment().requireView().findViewById<View>(android.R.id.empty).isShown)
        assertTrue(isLoadingShown())
        reading.complete(Unit)
        await(notes)
        assertFalse(isLoadingShown())
    }

    @Test
    fun aListReadAtOnceNeverShowsThatItIsLoading() {
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        // Without advancing the clock, so that the delay cannot pass before the list is in.
        val deadline = System.currentTimeMillis() + 5_000
        while (fragment().mNotesAdapter.currentList.size != notes.size && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(notes.size, fragment().mNotesAdapter.currentList.size)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertFalse(isLoadingShown())
    }

    @Test
    fun anEmptyListReadAgainKeepsSayingThatItIsEmpty() {
        trashRows = emptyList()
        launch()
        activity().selectTrashTag()
        await(trashRows)
        gate = CompletableDeferred()

        activity().onNotesChanged()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertTrue(fragment().requireView().findViewById<View>(android.R.id.empty).isShown)
        assertFalse(isLoadingShown())
    }

    @Test
    fun aClosedSearchThatFoundNothingDoesNotSayThatTheListIsEmpty() {
        launch()
        searchItem().expandActionView()
        ScreenshotHarness.settle()
        fragment().searchNotes("nothing", true)
        await(emptyList())
        gate = CompletableDeferred()

        searchItem().collapseActionView()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertFalse(fragment().requireView().findViewById<View>(android.R.id.empty).isShown)
        assertTrue(isLoadingShown())
    }

    @Test
    fun aSearchOpenedFromAnEmptyTagDoesNotSayThatNothingWasFound() {
        tagRows = emptyList()
        launch()
        selectWorkTag()
        gate = CompletableDeferred()

        searchItem().expandActionView()

        assertReading()
    }

    @Test
    fun aClearedSearchThatFoundNothingDoesNotSayThatNothingWasFound() {
        launch()
        searchItem().expandActionView()
        ScreenshotHarness.settle()
        val search = field<SearchView>("mSearchView")
        search.setQuery("nothing", true)
        await(emptyList())
        gate = CompletableDeferred()

        search.setQuery("", false)

        assertReading()
    }

    @Test
    fun aSearchWidenedFromAnEmptyTagDoesNotSayThatNothingWasFound() {
        tagRows = emptyList()
        launch()
        selectWorkTag()
        searchItem().expandActionView()
        await(notes)
        tagChip().performClick()
        await(emptyList())
        gate = CompletableDeferred()

        tagChip().performClick()

        assertReading()
    }

    @Test
    fun aSearchThatFoundNothingKeepsSayingSoDuringASync() {
        launch()
        searchItem().expandActionView()
        ScreenshotHarness.settle()
        fragment().searchNotes("nothing", true)
        await(emptyList())
        gate = CompletableDeferred()

        activity().onNotesChanged()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertTrue(fragment().requireView().findViewById<View>(android.R.id.empty).isShown)
        assertFalse(isLoadingShown())
    }

    @Test
    fun aClearedSearchThatFoundNothingSaysNothingWhileTheListIsRead() {
        launch()
        searchItem().expandActionView()
        ScreenshotHarness.settle()
        val searchView = searchItem().actionView as SearchView
        searchView.setQuery("nothing", true)
        await(emptyList())
        val empty = fragment().requireView().findViewById<View>(android.R.id.empty)
        assertTrue(empty.isShown)
        gate = CompletableDeferred()

        searchView.findViewById<View>(androidx.appcompat.R.id.search_close_btn).performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertFalse(empty.isShown)
        assertTrue(isLoadingShown())
        gate!!.complete(Unit)
        await(notes)
    }

    @Test
    fun theRowsOfAListLeftBehindGiveWayWhenTheNextOneTakesAWhile() {
        launch()
        activity().selectTrashTag()
        await(trashRows)
        val reading = CompletableDeferred<Unit>()
        gate = reading
        val rowList = fragment().requireView().findViewById<View>(android.R.id.list)

        activity().selectDefaultTag()
        // They stay for now, as a list read at once replaces them without a spinner in between.
        assertTrue(rowList.isShown)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertFalse(rowList.isShown)
        assertTrue(isLoadingShown())
        reading.complete(Unit)
        await(notes)
        assertTrue(rowList.isShown)
        assertFalse(isLoadingShown())

        // A list read again keeps its rows.
        gate = CompletableDeferred()
        activity().onNotesChanged()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertTrue(rowList.isShown)
        assertFalse(isLoadingShown())
    }

    @Test
    fun aMenuRebuiltDuringASearchThatFoundNothingDoesNotHideThatItDid() {
        launch()
        searchItem().expandActionView()
        ScreenshotHarness.settle()
        field<SearchView>("mSearchView").setQuery("nothing", true)
        await(emptyList())
        gate = CompletableDeferred()

        activity().invalidateOptionsMenu()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertTrue(fragment().requireView().findViewById<View>(android.R.id.empty).isShown)
        assertFalse(isLoadingShown())
    }

    private fun assertReading() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertFalse(fragment().requireView().findViewById<View>(android.R.id.empty).isShown)
        assertTrue(isLoadingShown())
    }

    private fun tagChip(): Chip {
        ScreenshotHarness.settle()
        fun chips(view: View): List<Chip> = when (view) {
            is Chip -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { chips(view.getChildAt(it)) }
            else -> emptyList()
        }
        return chips(activity().window.decorView).single { "work" in it.text }
    }

    @Test
    fun goingBackBeforeTheNextListIsReadKeepsTheRowsOfTheFirst() {
        launch()
        scrollTo(10)
        val rowList = fragment().requireView().findViewById<View>(android.R.id.list)
        gate = CompletableDeferred()

        activity().selectTrashTag()
        activity().selectDefaultTag()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertTrue(rowList.isShown)
        assertFalse(isLoadingShown())

        // And once the loading text has taken their place.
        activity().selectTrashTag()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertTrue(isLoadingShown())
        activity().selectDefaultTag()

        assertTrue(rowList.isShown)
        assertFalse(isLoadingShown())
    }

    @Test
    fun theRowsThatGaveWayToTheLoadingTextDoNotComeBackWithTheNextList() {
        launch()
        val reading = CompletableDeferred<Unit>()
        gate = reading
        activity().selectTrashTag()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertRowsComeAlone(trashRows) { reading.complete(Unit) }
    }

    @Test
    fun theRowsFromBeforeAnEmptyListDoNotComeBackWithTheNextOne() {
        trashRows = emptyList()
        launch()
        activity().selectTrashTag()
        await(trashRows)
        rows = notes.drop(30)

        assertRowsComeAlone(rows) { activity().selectDefaultTag() }
    }

    @Test
    fun keyboardFocusComesBackToTheRowsAfterTheLoadingText() {
        launch(inTouchMode = false)
        searchItem().expandActionView()
        ScreenshotHarness.settle()
        fragment().searchNotes("note1", true)
        await(notes.filter { "note1" in it })
        assertTrue(layoutManager().findViewByPosition(2)!!.requestFocus())
        ScreenshotHarness.settle()
        val rowList = fragment().requireView().findViewById<View>(android.R.id.list)
        val reading = CompletableDeferred<Unit>()
        gate = reading

        searchItem().collapseActionView()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertTrue(isLoadingShown())
        assertFalse(rowList.hasFocus())
        reading.complete(Unit)
        settleFor(1_000)

        assertTrue(rowList.hasFocus())
    }

    // Looked at frame by frame, as a row on its way out is still drawn.
    private fun assertRowsComeAlone(keys: List<String>, read: () -> Unit) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        read()
        val deadline = System.currentTimeMillis() + 5_000
        fun shown() = fragment().mNotesAdapter.currentList.map { it.item.simperiumKey }
        while (shown() != keys && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(keys, shown())
        val rowList = fragment().requireView().findViewById<RecyclerView>(android.R.id.list)
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            val drawn = (0 until rowList.childCount)
                .map { rowList.getChildAt(it).findViewById<TextView>(R.id.note_title).text.toString() }
            assertEquals(emptyList<String>(), drawn - keys.toSet())
        }
    }

    private fun isLoadingShown(): Boolean {
        val message = activity().getString(R.string.loading_notes)
        fun shown(view: View): Boolean = view is TextView && view.text == message && view.isShown ||
            view is ViewGroup && (0 until view.childCount).any { shown(view.getChildAt(it)) }
        return shown(fragment().requireView())
    }

    @Test
    fun aNoteAddedToAListAtItsTopShows() {
        launch()

        refresh(listOf("added") + notes)

        assertEquals("added", firstVisible())
    }

    @Test
    fun aNoteThatMovesToTheTopShows() {
        launch()

        refresh(listOf("note2") + (notes - "note2"))

        assertEquals("note2", firstVisible())
    }

    @Test
    fun allNotesPickedAfterAShorterListShowsItsTop() {
        launch()
        activity().selectTrashTag()
        await(trashRows)

        activity().selectDefaultTag()
        await(notes)

        assertEquals("note0", firstVisible())
    }

    @Test
    fun anotherListPickedWhileScrolledDownShowsItsTop() {
        launch()
        scrollTo(30)

        activity().selectTrashTag()
        await(trashRows)

        assertEquals("note20", firstVisible())
    }

    @Test
    fun aNewSortOrderShowsTheTop() {
        launch()
        scrollTo(10)

        sort = SortOrder.CONTENT_ASC
        NotesActivity::class.java.getDeclaredMethod("onPreferencesResult")
            .apply { isAccessible = true }
            .invoke(activity())
        await(notes.reversed())

        assertEquals("note49", firstVisible())
    }

    // For predictive animations RecyclerView reorders every move and change on the main thread, which for a long list
    // that changes its order takes minutes. Without them it applies them in one pass.
    @Test
    fun aReversedLongListIsAppliedWithoutReorderingItsMoves() {
        rows = (0 until 2_000).map { "long$it" }
        launch()
        scrollTo(10)

        // As when a sync changes the date of most notes.
        refresh(rows.reversed())

        assertFalse(layoutManager().supportsPredictiveItemAnimations())
    }

    @Test
    fun aLongListInANewSortOrderIsShownWithoutComparingItWithTheOldOne() {
        rows = (0 until 2_000).map { "long$it" }
        launch()
        scrollTo(10)
        diffs.hold()

        val recyclerView = fragment().requireView().findViewById<RecyclerView>(android.R.id.list)
        val animator = recyclerView.itemAnimator
        assertNotNull(animator)

        sort = SortOrder.CONTENT_ASC
        NotesActivity::class.java.getDeclaredMethod("onPreferencesResult")
            .apply { isAccessible = true }
            .invoke(activity())
        await(rows.reversed())

        assertEquals(0, diffs.heldCount())
        assertEquals("long1999", firstVisible())
        // It sat out the swap, so the old rows did not fade out first, and is back for the changes to come.
        assertSame(animator, recyclerView.itemAnimator)
    }

    @Test
    fun keyboardFocusStaysInTheListWhenItsNoteGoes() {
        // As with a hardware keyboard.
        launch(inTouchMode = false)
        assertTrue(layoutManager().findViewByPosition(3)!!.requestFocus())
        ScreenshotHarness.settle()

        refresh(notes - "note3")

        assertTrue(fragment().requireView().findViewById<RecyclerView>(android.R.id.list).hasFocus())
    }

    @Test
    fun aListScrolledDownKeepsItsPlaceWhenAChangeArrives() {
        launch()
        scrollTo(10)

        refresh(listOf("added") + notes)

        assertEquals("note10", firstVisible())
    }

    @Test
    fun aRebuiltScreenKeepsItsPlace() {
        launch()
        scrollTo(10)

        controller.recreate()
        ScreenshotHarness.settle()
        await(notes)

        assertEquals("note10", firstVisible())
    }

    @Test
    fun selectingNotesKeepsThePlace() {
        launch()
        scrollTo(10)
        val item = fragment().mNotesAdapter.currentList[11].item

        fragment().onNoteLongClick(item, 11)
        ScreenshotHarness.settle()
        refresh(listOf("added") + notes)

        assertEquals("note10", firstVisible())
    }

    @Test
    fun pinnedNotesStayFirstWhenANoteArrivesBelowThem() {
        rows = listOf("pinned") + notes
        launch()

        refresh(listOf("pinned", "added") + notes)

        assertEquals("pinned", firstVisible())
    }

    @Test
    fun aNoteLinkScrollsToItsNote() {
        launch()

        // As a link does it: the note is selected, then scrolled to, before the selection is drawn.
        fragment().setNoteSelected("note30")
        activity().scrollToSelectedNote("note30")
        ScreenshotHarness.settle()

        assertShown("note30")
    }

    @Test
    fun aNoteLinkThatSwitchesTheListStillShowsItsNote() {
        launch()
        activity().selectTrashTag()
        await(trashRows)

        activity().selectDefaultTag()
        activity().scrollToSelectedNote("note30")
        await(notes)

        assertEquals("note30", firstVisible())
    }

    @Test
    fun aScrolledListKeepsItsPlaceWhenItsFirstNoteMovesAway() {
        launch()
        scrollTo(10, offset = -40)

        refresh(listOf("note10") + (notes - "note10"))

        // As the ListView did: the same row number, at the same height.
        assertEquals(10, layoutManager().findFirstVisibleItemPosition())
        assertEquals(-40, layoutManager().findViewByPosition(10)?.top)
    }

    @Test
    fun aScrolledListKeepsItsPlaceWhenItsFirstNoteMovesDown() {
        launch()
        scrollTo(10, offset = -40)
        val secondTop = layoutManager().findViewByPosition(11)!!.top

        // As when the oldest first order holds the note being edited in the pane.
        refresh(notes - "note10" + "note10")

        // The notes below it stay where they are.
        assertEquals(secondTop, layoutManager().findViewByPosition(10)?.top)
        assertEquals("note11", fragment().mNotesAdapter.currentList[10].item.simperiumKey)
    }

    @Test
    fun aScrolledListKeepsItsPlaceWhenItsFirstNoteSwapsWithTheNext() {
        launch()
        scrollTo(10, offset = -40)
        val secondTop = layoutManager().findViewByPosition(11)!!.top

        refresh(notes.take(10) + "note11" + "note10" + notes.drop(12))

        val second = fragment().mNotesAdapter.currentList.indexOfFirst { it.item.simperiumKey == "note11" }
        assertEquals(secondTop, layoutManager().findViewByPosition(second)?.top)
    }

    @Test
    fun aNoteInSightThatMovesToTheTopDoesNotTakeTheListWithIt() {
        launch()
        scrollTo(10, offset = -40)

        // As when it is pinned, or edited under the last modified order.
        refresh(listOf("note11") + (notes - "note11"))

        assertEquals(11, layoutManager().findFirstVisibleItemPosition())
        assertEquals(-40, layoutManager().findViewByPosition(11)?.top)
    }

    @Test
    fun twoNotesInSightThatMoveToTheTopDoNotTakeTheListWithThem() {
        launch()
        // One row down, where the first one moves as far as the two that pass it.
        scrollTo(1, offset = -40)

        refresh(listOf("note2", "note3") + (notes - "note2" - "note3"))

        assertEquals(3, layoutManager().findFirstVisibleItemPosition())
        assertEquals(-40, layoutManager().findViewByPosition(3)?.top)
    }

    @Test
    fun theNextNoteKeepsThePlaceWhenTheFirstAndTheThirdMoveDown() {
        launch()
        scrollTo(10, offset = -40)
        val secondTop = layoutManager().findViewByPosition(11)!!.top

        refresh(notes - "note10" - "note12" + "note10" + "note12")

        assertEquals(secondTop, layoutManager().findViewByPosition(10)?.top)
        assertEquals("note11", fragment().mNotesAdapter.currentList[10].item.simperiumKey)
    }

    @Test
    fun theFirstTwoNotesInSightMovingAwayTogetherKeepThePlace() {
        launch()
        scrollTo(10, offset = -40)

        // As when both are pinned at once.
        refresh(listOf("note10", "note11") + (notes - "note10" - "note11"))

        assertEquals(10, layoutManager().findFirstVisibleItemPosition())
        assertEquals(-40, layoutManager().findViewByPosition(10)?.top)
    }

    @Test
    fun aSyncThatAlsoAddsBesideTheFirstNoteInSightKeepsItInPlace() {
        launch()
        scrollTo(10)

        refresh((1..20).map { "new$it" } + notes.take(11) + "between" + notes.drop(11))

        assertEquals("note10", firstVisible())
    }

    @Test
    fun aNoteLinkDuringASearchDoesNotMoveALaterList() {
        launch()
        selectWorkTag()
        searchItem().expandActionView()
        ScreenshotHarness.settle()
        fragment().searchNotes("note", true)
        await(rows)

        activity().scrollToSelectedNote("note30")
        ScreenshotHarness.settle()
        searchItem().collapseActionView()
        await(tagRows)

        assertEquals("note10", firstVisible())
    }

    @Test
    fun theSecondOfTwoCloseChangesShows() {
        launch()

        diffs.hold()
        rows = listOf("first") + notes
        activity().onNotesChanged()
        awaitHeld(1)
        rows = listOf("second", "first") + notes
        activity().onNotesChanged()
        awaitHeld(2)
        diffs.release()
        await(rows)

        assertEquals("second", firstVisible())
    }

    @Test
    fun aListScrolledWhileAChangeIsOnItsWayKeepsItsPlace() {
        launch()

        diffs.hold()
        rows = listOf("added") + notes
        activity().onNotesChanged()
        awaitHeld(1)
        scrollTo(10)
        diffs.release()
        await(rows)

        assertEquals("note10", firstVisible())
    }

    @Test
    fun aRenamedTagKeepsItsPlace() {
        launch()
        selectWorkTag()
        scrollTo(10)

        tagRows = tagRows + "synced"
        activity().onNavigationTags(listOf(tag("Work")), false)
        await(tagRows)

        assertEquals("note20", firstVisible())
    }

    private fun selectWorkTag() {
        activity().onNavigationTags(listOf(tag("work")), false)
        ScreenshotHarness.settle()
        val menu = field<Menu>("mNavigationMenu")
        val item = (0 until menu.size()).map(menu::getItem).single { it.title.toString() == "work" }
        menu.performIdentifierAction(item.itemId, 0)
        await(tagRows)
    }

    // The key of a renamed tag stays; only its name changes here.
    private fun tag(name: String) = Tag("work").apply { this.name = name }

    private fun searchItem(): MenuItem = field("mSearchMenuItem")

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(name: String): T =
        NotesActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity()) as T

    private fun launch(inTouchMode: Boolean = true) {
        // As on a phone being touched. Outside touch mode a row holds focus, and the list scrolls to follow it.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(inTouchMode)
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        ScreenshotHarness.settle()
        await(rows)
        // The screen is full, with notes left below it.
        assertTrue(layoutManager().findLastVisibleItemPosition() < rows.size - 1)
    }

    private fun activity(): NotesActivity = controller.get()

    private fun fragment(): NoteListFragment = activity().getNoteListFragment()

    private fun layoutManager(): LinearLayoutManager =
        fragment().requireView().findViewById<RecyclerView>(android.R.id.list).layoutManager as LinearLayoutManager

    private fun refresh(keys: List<String>) {
        rows = keys
        activity().onNotesChanged()
        await(keys)
    }

    // For what may still be on its way, such as the drawer's tags and what they ask for.
    private fun settleFor(millis: Long) {
        val deadline = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ScreenshotHarness.settle()
        }
    }

    // The list is read on Dispatchers.IO, which idling the main looper does not wait for.
    private fun await(keys: List<String>) {
        fun shown() = fragment().mNotesAdapter.currentList.map { it.item.simperiumKey }
        val deadline = System.currentTimeMillis() + 5_000
        while (shown() != keys && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ScreenshotHarness.settle()
        }
        assertEquals(keys, shown())
        ScreenshotHarness.settle()
    }

    private fun awaitHeld(count: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (diffs.heldCount() < count && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ScreenshotHarness.settle()
        }
        assertEquals(count, diffs.heldCount())
    }

    private fun scrollTo(position: Int, offset: Int = 0) {
        layoutManager().scrollToPositionWithOffset(position, offset)
        ScreenshotHarness.settle()
    }

    private fun firstVisible(): String {
        val position = layoutManager().findFirstCompletelyVisibleItemPosition()
        return fragment().mNotesAdapter.currentList[position].item.simperiumKey
    }

    private fun assertShown(key: String) {
        val index = fragment().mNotesAdapter.currentList.indexOfFirst { it.item.simperiumKey == key }
        val shown = layoutManager().findFirstCompletelyVisibleItemPosition()..
            layoutManager().findLastCompletelyVisibleItemPosition()
        assertTrue("$key at $index is not among $shown", index in shown)
    }

    private fun cursorOf(keys: List<String>): Bucket.ObjectCursor<Note> {
        val objects = keys.map { key ->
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
            on { getObject() } doAnswer { objects[position] }
        }
    }

    // Runs a diff at once, or keeps it until released, as a busy background thread would.
    private class HoldableExecutor : Executor {
        private var held: MutableList<Runnable>? = null

        @Synchronized
        fun hold() {
            held = mutableListOf()
        }

        @Synchronized
        fun heldCount(): Int = held?.size ?: 0

        fun release() {
            val tasks = synchronized(this) { held.orEmpty().also { held = null } }
            tasks.forEach(Runnable::run)
        }

        override fun execute(command: Runnable) {
            if (synchronized(this) { held?.add(command) } != true) command.run()
        }
    }
}
