package com.automattic.simplenote.utils

import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.util.SparseArray
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.widgets.InNoteFindBarView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class InNoteFindControllerTest {
    private lateinit var findBar: InNoteFindBarView
    private lateinit var controller: InNoteFindController
    private lateinit var editTarget: FakeEditTarget
    private lateinit var previewTarget: FakePreviewTarget

    @Before
    fun setUp() {
        val baseContext = ApplicationProvider.getApplicationContext<Application>()
        val themedContext = ContextThemeWrapper(baseContext, R.style.Theme_Simplestyle)
        findBar = InNoteFindBarView(themedContext)
        findBar.visibility = View.GONE
        editTarget = FakeEditTarget("Alpha beta alpha\nGamma ALPHA delta")
        previewTarget = FakePreviewTarget()
        controller = InNoteFindController(
            findBar = findBar,
            debounceMillis = InNoteFindController.DEFAULT_DEBOUNCE_MILLIS,
            handler = Handler(Looper.getMainLooper()),
        ).apply {
            this.editTarget = this@InNoteFindControllerTest.editTarget
            this.previewTarget = this@InNoteFindControllerTest.previewTarget
        }
    }

    @Test
    fun findMatchesIsCaseInsensitiveAndNonOverlapping() {
        val matches = InNoteFindController.findMatches("aaaA aAa", "aa")
        assertEquals(listOf(0..1, 2..3, 5..6), matches)
        assertTrue(InNoteFindController.findMatches("hello", "").isEmpty())
        assertTrue(InNoteFindController.findMatches("", "hello").isEmpty())
    }

    @Test
    fun interactiveSearchDebouncesHighlightsAndWrapsAround() {
        controller.open(focusInput = false)
        assertEquals(View.VISIBLE, findBar.visibility)

        queryInput().setText("alpha")
        // Before debounce elapses, highlights are not yet applied.
        assertEquals(0, editTarget.lastMatches.size)

        advanceDebounce()

        assertEquals("1 of 3", matchCount().text.toString())
        assertEquals(3, editTarget.lastMatches.size)
        assertEquals(0, editTarget.lastActiveIndex)
        assertEquals(0, editTarget.lastScrolledOffset)
        assertTrue(previousButton().isEnabled)
        assertTrue(nextButton().isEnabled)

        nextButton().performClick()
        assertEquals("2 of 3", matchCount().text.toString())
        assertEquals(1, editTarget.lastActiveIndex)
        assertEquals(11, editTarget.lastScrolledOffset)

        nextButton().performClick()
        assertEquals("3 of 3", matchCount().text.toString())
        assertEquals(2, editTarget.lastActiveIndex)

        // Wrap around forward to first match.
        nextButton().performClick()
        assertEquals("1 of 3", matchCount().text.toString())
        assertEquals(0, editTarget.lastActiveIndex)

        // Wrap around backward to last match.
        previousButton().performClick()
        assertEquals("3 of 3", matchCount().text.toString())
        assertEquals(2, editTarget.lastActiveIndex)
    }

    @Test
    fun zeroAndSingleMatchDisableNavigationButtons() {
        controller.open(focusInput = false)

        queryInput().setText("missing")
        advanceDebounce()
        assertEquals("0 of 0", matchCount().text.toString())
        assertFalse(previousButton().isEnabled)
        assertFalse(nextButton().isEnabled)

        queryInput().setText("gamma")
        advanceDebounce()
        assertEquals("1 of 1", matchCount().text.toString())
        assertFalse(previousButton().isEnabled)
        assertFalse(nextButton().isEnabled)
    }

    @Test
    fun staticMatchHandoffTransitionsCleanlyToInteractiveQuery() {
        assertTrue(controller.setStaticMatchOffsets("0 0 0 5 0 0 11 5", scrollToCurrent = true))
        assertEquals(View.VISIBLE, findBar.visibility)
        assertEquals("1 of 2", matchCount().text.toString())
        assertEquals(0, editTarget.lastStaticByteOffset)

        nextButton().performClick()
        assertEquals("2 of 2", matchCount().text.toString())
        assertEquals(11, editTarget.lastStaticByteOffset)

        // Entering an interactive query clears static matches and runs live matching.
        queryInput().setText("alpha")
        advanceDebounce()

        assertTrue(editTarget.staticMatchesCleared)
        assertTrue(controller.isInteractiveQueryActive())
        assertEquals("1 of 3", matchCount().text.toString())

        // Clearing query resets count and highlights without reopening static matches.
        queryInput().setText("")
        assertEquals("0 of 0", matchCount().text.toString())
        assertTrue(editTarget.interactiveClearedCount > 0)
    }

    @Test
    fun editorContentChangeRematchesWithoutScrolling() {
        controller.open(focusInput = false)
        queryInput().setText("alpha")
        advanceDebounce()
        nextButton().performClick()
        assertEquals("2 of 3", matchCount().text.toString())
        val scrollCountBeforeEdit = editTarget.scrollCallCount

        editTarget.text = "Alpha beta alpha gamma alpha delta alpha"
        controller.onEditorContentChanged()
        advanceDebounce()

        assertEquals("2 of 4", matchCount().text.toString())
        assertEquals(scrollCountBeforeEdit, editTarget.scrollCallCount)
    }

    @Test
    fun switchingBetweenEditAndPreviewModesCoordinatesTargets() {
        controller.open(focusInput = false)
        queryInput().setText("alpha")
        advanceDebounce()
        assertEquals("1 of 3", matchCount().text.toString())

        previewTarget.nextResult = Pair(0, 2)
        controller.setPreviewMode(true)
        assertTrue(editTarget.interactiveClearedCount > 0)
        assertEquals("alpha", previewTarget.lastQuery)
        assertEquals("1 of 2", matchCount().text.toString())

        nextButton().performClick()
        assertEquals(listOf(true), previewTarget.findNextCalls)
        previousButton().performClick()
        assertEquals(listOf(true, false), previewTarget.findNextCalls)

        controller.setPreviewMode(false)
        assertTrue(previewTarget.clearedCount > 0)
        assertEquals("1 of 3", matchCount().text.toString())
    }

    @Test
    fun closeClearsHighlightsAndReturnsFocusToEditor() {
        controller.open(focusInput = false)
        queryInput().setText("alpha")
        advanceDebounce()

        closeButton().performClick()

        assertFalse(controller.isBarOpen())
        assertEquals(View.GONE, findBar.visibility)
        assertEquals("", controller.getQuery())
        assertTrue(editTarget.interactiveClearedCount > 0)
        assertTrue(previewTarget.clearedCount > 0)
        assertEquals(1, editTarget.focusEditorCount)
    }

    @Test
    fun saveAndRestoreStatePreservesQueryAndActiveIndex() {
        controller.open(focusInput = false)
        queryInput().setText("alpha")
        advanceDebounce()
        nextButton().performClick()
        assertEquals("2 of 3", matchCount().text.toString())

        val outState = Bundle()
        controller.saveState(outState)

        val restoredBar = InNoteFindBarView(findBar.context).apply { visibility = View.GONE }
        val restoredEditTarget = FakeEditTarget(editTarget.text)
        val restored = InNoteFindController(restoredBar, debounceMillis = 0L).apply {
            this.editTarget = restoredEditTarget
        }
        restored.restoreState(outState)
        restored.onNoteLoaded()

        assertTrue(restored.isBarOpen())
        assertEquals("alpha", restored.getQuery())
        assertEquals(1, restored.getActiveIndex())
        assertEquals("2 of 3", restoredBar.findViewById<TextView>(R.id.find_match_count).text.toString())
    }

    @Test
    fun findMatchesStopsWhereTheNoteListSearchStops() {
        assertEquals(8_000, InNoteFindController.findMatches("e".repeat(10_000), "e").size)
    }

    @Test
    fun aBarTheUserOpenedStaysOpenAfterARebuildWhenTheEditorClearsItsMatches() {
        controller.open(focusInput = false)
        val outState = Bundle()
        controller.saveState(outState)
        val restoredBar = InNoteFindBarView(findBar.context)
        val restored = InNoteFindController(restoredBar).apply { restoreState(outState) }

        restored.onStaticMatchesCleared()

        assertTrue(restored.isBarOpen())
        assertEquals(View.VISIBLE, restoredBar.visibility)
    }

    @Test
    fun theBarOfANoteListSearchGoesWithItsMatches() {
        controller.setStaticMatchOffsets("0 0 0 5")

        controller.onStaticMatchesCleared()

        assertFalse(controller.isBarOpen())
        assertEquals(View.GONE, findBar.visibility)
    }

    @Test
    fun aLongNoteIsSearchedOffTheMainThread() {
        val searches = mutableListOf<Runnable>()
        val longNoteController = controllerWithQueuedSearches(searches)
        editTarget.text = "a".repeat(30_000) + " alpha"

        longNoteController.open(focusInput = false)
        queryInput().setText("alpha")
        advanceDebounce()

        assertEquals("0 of 0", matchCount().text.toString())
        searches.removeAt(0).run()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("1 of 1", matchCount().text.toString())
    }

    @Test
    fun aSearchThatEndsAfterTheBarIsClosedIsDropped() {
        val searches = mutableListOf<Runnable>()
        val longNoteController = controllerWithQueuedSearches(searches)
        editTarget.text = "a".repeat(30_000) + " alpha"
        longNoteController.open(focusInput = false)
        queryInput().setText("alpha")
        advanceDebounce()

        longNoteController.close()
        searches.removeAt(0).run()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("0 of 0", matchCount().text.toString())
        assertTrue(editTarget.lastMatches.isEmpty())
    }

    private fun controllerWithQueuedSearches(searches: MutableList<Runnable>) =
        InNoteFindController(findBar, searchExecutor = { searches.add(it) }).apply {
            editTarget = this@InNoteFindControllerTest.editTarget
        }

    @Test
    fun restoredViewStateDoesNotRestartTheSearchAtTheFirstMatch() {
        controller.open(focusInput = false)
        queryInput().setText("alpha")
        advanceDebounce()
        nextButton().performClick()

        val restoredBar = restoreAsAfterARebuild()

        assertEquals("2 of 3", restoredBar.findViewById<TextView>(R.id.find_match_count).text.toString())
    }

    @Test
    fun restoredViewStateKeepsTheCountOfTheNoteListSearch() {
        controller.setStaticMatchOffsets("0 0 0 5 0 0 11 5")
        nextButton().performClick()

        val restoredBar = restoreAsAfterARebuild()

        assertEquals("2 of 2", restoredBar.findViewById<TextView>(R.id.find_match_count).text.toString())
    }

    // As an activity does it: its own state first in onCreate, then the views' state.
    private fun restoreAsAfterARebuild(): InNoteFindBarView {
        val outState = Bundle()
        controller.saveState(outState)
        val viewState = SparseArray<Parcelable>()
        findBar.saveHierarchyState(viewState)

        val restoredBar = InNoteFindBarView(findBar.context).apply { visibility = View.GONE }
        InNoteFindController(restoredBar).apply {
            editTarget = FakeEditTarget(this@InNoteFindControllerTest.editTarget.text)
            restoreState(outState)
            onNoteLoaded()
        }
        restoredBar.restoreHierarchyState(viewState)
        advanceDebounce()
        return restoredBar
    }

    private fun advanceDebounce() {
        shadowOf(Looper.getMainLooper()).idleFor(InNoteFindController.DEFAULT_DEBOUNCE_MILLIS + 50L, TimeUnit.MILLISECONDS)
    }

    private fun queryInput(): EditText = findBar.findViewById(R.id.find_query_input)
    private fun matchCount(): TextView = findBar.findViewById(R.id.find_match_count)
    private fun previousButton(): ImageButton = findBar.findViewById(R.id.button_previous)
    private fun nextButton(): ImageButton = findBar.findViewById(R.id.button_next)
    private fun closeButton(): ImageButton = findBar.findViewById(R.id.button_close_find)

    private class FakeEditTarget(var text: CharSequence) : InNoteFindController.EditFindTarget {
        var lastMatches: List<IntRange> = emptyList()
        var lastActiveIndex: Int = -1
        var lastScrolledOffset: Int = -1
        var scrollCallCount: Int = 0
        var lastStaticByteOffset: Int = -1
        var staticMatchesCleared: Boolean = false
        var interactiveClearedCount: Int = 0
        var focusEditorCount: Int = 0

        override fun getEditableText(): CharSequence = text

        override fun applyInteractiveFindHighlights(matches: List<IntRange>, activeIndex: Int) {
            lastMatches = matches
            lastActiveIndex = activeIndex
        }

        override fun clearInteractiveFindHighlights() {
            interactiveClearedCount++
            lastMatches = emptyList()
        }

        override fun scrollToCharacterOffset(offset: Int) {
            lastScrolledOffset = offset
            scrollCallCount++
        }

        override fun scrollToStaticMatchByteOffset(byteOffset: Int) {
            lastStaticByteOffset = byteOffset
        }

        override fun clearStaticSearchMatches() {
            staticMatchesCleared = true
        }

        override fun focusEditorContent() {
            focusEditorCount++
        }
    }

    private class FakePreviewTarget : InNoteFindController.PreviewFindTarget {
        var lastQuery: String? = null
        var nextResult: Pair<Int, Int> = Pair(0, 0)
        val findNextCalls = mutableListOf<Boolean>()
        var clearedCount: Int = 0

        override fun findAllInPreview(query: String, onResults: (activeOrdinal: Int, total: Int) -> Unit) {
            lastQuery = query
            onResults(nextResult.first, nextResult.second)
        }

        override fun findNextInPreview(forward: Boolean) {
            findNextCalls.add(forward)
        }

        override fun clearPreviewFindMatches() {
            clearedCount++
        }
    }
}
