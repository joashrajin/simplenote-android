package com.automattic.simplenote.utils

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.utils.MatchOffsetHighlighter.Companion.MATCH_INDEX_COUNT
import com.automattic.simplenote.utils.MatchOffsetHighlighter.Companion.MATCH_INDEX_START
import com.automattic.simplenote.widgets.InNoteFindBarView
import java.util.concurrent.Executor

class InNoteFindController(
    private val findBar: InNoteFindBarView,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val searchExecutor: Executor = Executor { Thread(it).start() }
) {
    interface EditFindTarget {
        fun getEditableText(): CharSequence?
        fun applyInteractiveFindHighlights(matches: List<IntRange>, activeIndex: Int)
        fun clearInteractiveFindHighlights()
        fun scrollToCharacterOffset(offset: Int)
        fun scrollToStaticMatchByteOffset(byteOffset: Int)
        fun clearStaticSearchMatches()
        fun focusEditorContent()

        /** Whether the editor shows text to search. */
        val isTextSearchable: Boolean
            get() = true
    }

    interface PreviewFindTarget {
        fun findAllInPreview(query: String, onResults: (activeOrdinal: Int, total: Int) -> Unit)
        fun findNextInPreview(forward: Boolean)
        fun clearPreviewFindMatches()
    }

    var editTarget: EditFindTarget? = null
    var previewTarget: PreviewFindTarget? = null

    private var isOpen = false
        set(value) {
            field = value
            reportOpenedByUser()
        }

    // Not only the bar of a note list search, which goes when its matches do.
    private var isOpenedByUser = false
        set(value) {
            field = value
            reportOpenedByUser()
        }

    /** Told whether there is a bar that the user opened, which is what Back closes. */
    var onOpenedByUserChanged: ((Boolean) -> Unit)? = null
        set(value) {
            field = value
            reportOpenedByUser()
        }
    private var isPreviewMode = false
    private var query = ""
    private var matches: List<IntRange> = emptyList()
    private var activeIndex = 0
    private var previewTotalMatches = 0
    private var previewActiveIndex = 0
    private var staticMatchOffsets: IntArray? = null
    private var staticMatchIndex = 0
    private var staticMatchesCleared = false
    private var pendingSearchRunnable: Runnable? = null
    private var searchGeneration = 0

    init {
        findBar.setListener(object : InNoteFindBarView.Listener {
            override fun onQueryChanged(query: String) {
                this@InNoteFindController.onQueryChanged(query)
            }

            override fun onPreviousClicked() {
                navigatePrevious()
            }

            override fun onNextClicked() {
                navigateNext()
            }

            override fun onCloseClicked() {
                close(returnFocusToEditor = true)
            }
        })
    }

    private fun reportOpenedByUser() {
        onOpenedByUserChanged?.invoke(isOpen && isOpenedByUser)
    }

    fun isBarOpen(): Boolean = isOpen

    fun isInteractiveQueryActive(): Boolean = isOpen && query.isNotEmpty()

    fun isStaticMatchesCleared(): Boolean = staticMatchesCleared

    fun getQuery(): String = query

    /** Whether the text has matches of the query, which the view is scrolled to. */
    fun hasTextMatches(): Boolean = isOpen && !isPreviewMode && query.isNotEmpty() && matches.isNotEmpty()

    fun scrollToActiveMatch() {
        if (hasTextMatches()) {
            editTarget?.scrollToCharacterOffset(matches[activeIndex].first)
        }
    }

    fun getActiveIndex(): Int = if (isPreviewMode) previewActiveIndex else activeIndex

    fun getMatchCount(): Int = when {
        query.isNotEmpty() && isPreviewMode -> previewTotalMatches
        query.isNotEmpty() -> matches.size
        else -> staticMatchOffsets?.size ?: 0
    }

    fun getCurrentStaticMatchByteOffset(): Int = findCurrentStaticMatchByteOffset() ?: 0

    /** Null without matches of a note list search. */
    fun findCurrentStaticMatchByteOffset(): Int? = staticMatchOffsets?.getOrNull(staticMatchIndex)

    fun resetStaticMatchOffsets(matchOffsets: String?, scrollToCurrent: Boolean = true): Boolean {
        staticMatchesCleared = false
        staticMatchOffsets = null
        staticMatchIndex = 0
        return setStaticMatchOffsets(matchOffsets, scrollToCurrent)
    }

    fun setStaticMatchOffsets(matchOffsets: String?, scrollToCurrent: Boolean = true): Boolean {
        if (staticMatchesCleared) {
            return false
        }
        val parsed = staticMatchOffsets ?: parseStaticMatchOffsets(matchOffsets)
        if (parsed.isEmpty()) {
            staticMatchOffsets = null
            return false
        }

        staticMatchOffsets = parsed
        staticMatchIndex = staticMatchIndex.coerceIn(0, parsed.lastIndex)
        if (!isOpen || query.isEmpty()) {
            isOpen = true
            findBar.visibility = View.VISIBLE
            findBar.updateMatchStatus(staticMatchIndex + 1, parsed.size)
            if (scrollToCurrent) {
                editTarget?.scrollToStaticMatchByteOffset(parsed[staticMatchIndex])
            }
        }
        return true
    }

    fun setBarVisible(isVisible: Boolean) {
        if (isVisible) {
            if (query.isNotEmpty() || staticMatchOffsets?.isNotEmpty() == true) {
                isOpen = true
                findBar.visibility = View.VISIBLE
            }
        } else {
            isOpen = false
            findBar.visibility = View.GONE
        }
    }

    fun onStaticMatchesCleared() {
        if (isInteractiveQueryActive()) {
            return
        }
        staticMatchesCleared = true
        staticMatchOffsets = null
        staticMatchIndex = 0
        if (query.isEmpty()) {
            if (!isOpenedByUser) {
                isOpen = false
                findBar.visibility = View.GONE
            }
            findBar.updateMatchStatus(0, 0)
        }
    }

    /** A bar without a query doesn't follow to another note. One with a query does, and starts at its first match. */
    fun onNoteLeft() {
        if (query.isNotEmpty()) {
            cancelPendingSearch()
            matches = emptyList()
            activeIndex = 0
            previewActiveIndex = 0
            return
        }
        isOpenedByUser = false
        isOpen = false
        findBar.visibility = View.GONE
    }

    fun open(focusInput: Boolean = true) {
        isOpen = true
        isOpenedByUser = true
        findBar.visibility = View.VISIBLE
        if (query.isNotEmpty()) {
            findBar.setQuerySilently(query)
            executeSearch(scrollToActive = true, preserveIndex = true)
        } else if (!isPreviewMode && staticMatchOffsets?.isNotEmpty() == true) {
            val offsets = staticMatchOffsets!!
            findBar.updateMatchStatus(staticMatchIndex + 1, offsets.size)
        } else {
            findBar.updateMatchStatus(0, 0)
        }
        if (focusInput) {
            findBar.focusQueryInput(showKeyboard = true)
        }
    }

    fun close(returnFocusToEditor: Boolean = true) {
        dropQuery()
        val hadStaticMatches = staticMatchOffsets != null
        isOpen = false
        staticMatchOffsets = null
        staticMatchIndex = 0
        if (hadStaticMatches) {
            staticMatchesCleared = true
        }
        // The text can still show matches of a note list search that the bar no longer has.
        editTarget?.clearStaticSearchMatches()
        findBar.updateMatchStatus(0, 0)
        findBar.visibility = View.GONE
        if (returnFocusToEditor && !isPreviewMode) {
            editTarget?.focusEditorContent()
        }
    }

    /** Forgets the query and its highlights, and leaves the bar as it is. */
    fun dropQuery() {
        cancelPendingSearch()
        isOpenedByUser = false
        query = ""
        matches = emptyList()
        activeIndex = 0
        previewTotalMatches = 0
        previewActiveIndex = 0
        editTarget?.clearInteractiveFindHighlights()
        previewTarget?.clearPreviewFindMatches()
        findBar.setQuerySilently("")
    }

    fun setPreviewMode(preview: Boolean) {
        if (isPreviewMode == preview) {
            return
        }
        isPreviewMode = preview
        cancelPendingSearch()
        if (closeWithoutText() || !isOpen) {
            return
        }
        if (preview) {
            editTarget?.clearInteractiveFindHighlights()
            if (query.isNotEmpty()) {
                executeSearch(scrollToActive = true, preserveIndex = false)
            } else {
                findBar.updateMatchStatus(0, 0)
            }
        } else {
            previewTarget?.clearPreviewFindMatches()
            previewTotalMatches = 0
            previewActiveIndex = 0
            if (query.isNotEmpty()) {
                executeSearch(scrollToActive = true, preserveIndex = false)
            } else if (staticMatchOffsets?.isNotEmpty() == true) {
                val offsets = staticMatchOffsets!!
                findBar.updateMatchStatus(staticMatchIndex + 1, offsets.size)
            } else {
                findBar.updateMatchStatus(0, 0)
            }
        }
    }

    fun onEditorContentChanged() {
        if (closeWithoutText() || !isInteractiveQueryActive() || isPreviewMode) {
            return
        }
        scheduleSearch(scrollToActive = false, preserveIndex = true)
    }

    fun onNoteLoaded() {
        if (closeWithoutText() || !isOpen) {
            return
        }
        if (query.isNotEmpty()) {
            executeSearch(scrollToActive = true, preserveIndex = true)
        } else if (!isPreviewMode && staticMatchOffsets?.isNotEmpty() == true) {
            val offsets = staticMatchOffsets!!
            findBar.updateMatchStatus(staticMatchIndex + 1, offsets.size)
        }
    }

    // Over an editor with no text to search the bar has nothing to do. Returns whether it closed for that.
    private fun closeWithoutText(): Boolean {
        if (!isOpen || isPreviewMode || editTarget?.isTextSearchable != false) {
            return false
        }
        close(returnFocusToEditor = false)
        return true
    }

    fun onPreviewContentLoaded() {
        if (isOpen && isPreviewMode && query.isNotEmpty()) {
            executeSearch(scrollToActive = false, preserveIndex = false)
        }
    }

    fun navigatePrevious() {
        if (!isOpen) {
            return
        }
        if (query.isEmpty()) {
            navigateStatic(delta = -1)
        } else if (isPreviewMode) {
            if (previewTotalMatches > 0) {
                previewTarget?.findNextInPreview(forward = false)
            }
        } else if (matches.isNotEmpty()) {
            activeIndex = (activeIndex - 1 + matches.size) % matches.size
            editTarget?.applyInteractiveFindHighlights(matches, activeIndex)
            editTarget?.scrollToCharacterOffset(matches[activeIndex].first)
            findBar.updateMatchStatus(activeIndex + 1, matches.size)
        }
    }

    fun navigateNext() {
        if (!isOpen) {
            return
        }
        if (query.isEmpty()) {
            navigateStatic(delta = 1)
        } else if (isPreviewMode) {
            if (previewTotalMatches > 0) {
                previewTarget?.findNextInPreview(forward = true)
            }
        } else if (matches.isNotEmpty()) {
            activeIndex = (activeIndex + 1) % matches.size
            editTarget?.applyInteractiveFindHighlights(matches, activeIndex)
            editTarget?.scrollToCharacterOffset(matches[activeIndex].first)
            findBar.updateMatchStatus(activeIndex + 1, matches.size)
        }
    }

    fun saveState(outState: Bundle) {
        outState.putBoolean(STATE_FIND_OPEN, isOpen)
        outState.putBoolean(STATE_FIND_OPENED_BY_USER, isOpenedByUser)
        outState.putString(STATE_FIND_QUERY, query)
        outState.putInt(STATE_FIND_ACTIVE_INDEX, activeIndex)
        outState.putInt(STATE_MATCHES_INDEX, staticMatchIndex)
        outState.putIntArray(STATE_MATCHES_LOCATIONS, staticMatchOffsets)
        outState.putBoolean(STATE_MATCHES_CLEARED, staticMatchesCleared)
    }

    fun restoreState(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) {
            return
        }
        isOpen = savedInstanceState.getBoolean(STATE_FIND_OPEN, false)
        isOpenedByUser = savedInstanceState.getBoolean(STATE_FIND_OPENED_BY_USER, false)
        query = savedInstanceState.getString(STATE_FIND_QUERY, "")
        activeIndex = savedInstanceState.getInt(STATE_FIND_ACTIVE_INDEX, 0)
        staticMatchIndex = savedInstanceState.getInt(STATE_MATCHES_INDEX, 0)
        staticMatchOffsets = savedInstanceState.getIntArray(STATE_MATCHES_LOCATIONS)
        staticMatchesCleared = savedInstanceState.getBoolean(STATE_MATCHES_CLEARED, false)

        if (isOpen) {
            findBar.visibility = View.VISIBLE
            findBar.setQuerySilently(query)
            if (query.isEmpty() && staticMatchOffsets?.isNotEmpty() == true) {
                val offsets = staticMatchOffsets!!
                staticMatchIndex = staticMatchIndex.coerceIn(0, offsets.lastIndex)
                findBar.updateMatchStatus(staticMatchIndex + 1, offsets.size)
            } else if (query.isEmpty()) {
                findBar.updateMatchStatus(0, 0)
            }
        }
    }

    fun destroy() {
        cancelPendingSearch()
    }

    private fun onQueryChanged(newQuery: String) {
        isOpenedByUser = true
        if (newQuery.isNotEmpty() && staticMatchOffsets != null) {
            staticMatchOffsets = null
            staticMatchIndex = 0
            staticMatchesCleared = true
            editTarget?.clearStaticSearchMatches()
        }
        query = newQuery
        if (newQuery.isEmpty()) {
            cancelPendingSearch()
            matches = emptyList()
            activeIndex = 0
            previewTotalMatches = 0
            previewActiveIndex = 0
            editTarget?.clearInteractiveFindHighlights()
            previewTarget?.clearPreviewFindMatches()
            findBar.updateMatchStatus(0, 0)
            return
        }
        scheduleSearch(scrollToActive = true, preserveIndex = false)
    }

    private fun navigateStatic(delta: Int) {
        val offsets = staticMatchOffsets ?: return
        if (offsets.isEmpty()) {
            return
        }
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.SEARCH_MATCH_TAPPED,
            AnalyticsTracker.CATEGORY_SEARCH,
            if (delta < 0) "search_match_tapped_previous" else "search_match_tapped_next"
        )
        staticMatchIndex = (staticMatchIndex + delta + offsets.size) % offsets.size
        editTarget?.scrollToStaticMatchByteOffset(offsets[staticMatchIndex])
        findBar.updateMatchStatus(staticMatchIndex + 1, offsets.size)
    }

    private fun scheduleSearch(scrollToActive: Boolean, preserveIndex: Boolean) {
        cancelPendingSearch()
        val runnable = Runnable {
            pendingSearchRunnable = null
            executeSearch(scrollToActive = scrollToActive, preserveIndex = preserveIndex)
        }
        pendingSearchRunnable = runnable
        if (debounceMillis <= 0L) {
            runnable.run()
        } else {
            handler.postDelayed(runnable, debounceMillis)
        }
    }

    private fun cancelPendingSearch() {
        pendingSearchRunnable?.let { handler.removeCallbacks(it) }
        pendingSearchRunnable = null
        searchGeneration++
    }

    private fun executeSearch(scrollToActive: Boolean, preserveIndex: Boolean) {
        if (!isOpen || query.isEmpty()) {
            return
        }
        if (isPreviewMode) {
            val target = previewTarget
            if (target == null) {
                previewTotalMatches = 0
                previewActiveIndex = 0
                findBar.updateMatchStatus(0, 0)
                return
            }
            target.findAllInPreview(query) { activeOrdinal, total ->
                if (!isOpen || !isPreviewMode || query.isEmpty()) {
                    return@findAllInPreview
                }
                previewTotalMatches = total
                previewActiveIndex = if (total > 0) activeOrdinal.coerceIn(0, total - 1) else 0
                findBar.updateMatchStatus(if (total > 0) previewActiveIndex + 1 else 0, total)
            }
        } else {
            searchText(scrollToActive, preserveIndex)
        }
    }

    private fun searchText(scrollToActive: Boolean, preserveIndex: Boolean) {
        val generation = ++searchGeneration
        val text = editTarget?.getEditableText() ?: ""
        if (text.length <= MAX_CHARS_SEARCHED_AT_ONCE) {
            showMatches(findMatches(text, query), scrollToActive, preserveIndex)
            return
        }

        val snapshot = text.toString()
        val searched = query
        searchExecutor.execute {
            val found = findMatches(snapshot, searched)
            handler.post {
                if (generation == searchGeneration) {
                    showMatches(found, scrollToActive, preserveIndex)
                }
            }
        }
    }

    private fun showMatches(found: List<IntRange>, scrollToActive: Boolean, preserveIndex: Boolean) {
        matches = found
        if (found.isEmpty()) {
            activeIndex = 0
            editTarget?.clearInteractiveFindHighlights()
            findBar.updateMatchStatus(0, 0)
        } else {
            activeIndex = if (preserveIndex) {
                activeIndex.coerceIn(0, found.lastIndex)
            } else {
                0
            }
            editTarget?.applyInteractiveFindHighlights(found, activeIndex)
            if (scrollToActive) {
                editTarget?.scrollToCharacterOffset(found[activeIndex].first)
            }
            findBar.updateMatchStatus(activeIndex + 1, found.size)
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MILLIS = 150L

        // About as many as the note list's search can return.
        private const val MAX_MATCHES = 8_000

        // A longer note is searched off the main thread.
        private const val MAX_CHARS_SEARCHED_AT_ONCE = 20_000
        private const val STATE_FIND_OPEN = "IN_NOTE_FIND_OPEN"
        private const val STATE_FIND_OPENED_BY_USER = "IN_NOTE_FIND_OPENED_BY_USER"
        private const val STATE_FIND_QUERY = "IN_NOTE_FIND_QUERY"
        private const val STATE_FIND_ACTIVE_INDEX = "IN_NOTE_FIND_ACTIVE_INDEX"
        private const val STATE_MATCHES_INDEX = "MATCHES_INDEX"
        private const val STATE_MATCHES_LOCATIONS = "MATCHES_LOCATIONS"
        private const val STATE_MATCHES_CLEARED = "MATCHES_CLEARED"

        @JvmStatic
        fun findMatches(text: CharSequence, query: String): List<IntRange> {
            if (query.isEmpty() || text.isEmpty()) {
                return emptyList()
            }
            val result = ArrayList<IntRange>()
            var searchStart = 0
            while (result.size < MAX_MATCHES && searchStart <= text.length - query.length) {
                val found = text.indexOf(query, startIndex = searchStart, ignoreCase = true)
                if (found < 0) {
                    break
                }
                result.add(found until (found + query.length))
                searchStart = found + query.length
            }
            return result
        }

        @JvmStatic
        fun parseStaticMatchOffsets(matchOffsets: String?): IntArray {
            if (matchOffsets.isNullOrBlank()) {
                return IntArray(0)
            }
            val tokens = matchOffsets.trim().split("\\s+".toRegex())
            val uniqueStarts = LinkedHashSet<Int>()
            var i = 0
            while (i + MATCH_INDEX_COUNT <= tokens.size) {
                val start = tokens[i + MATCH_INDEX_START].toIntOrNull() ?: break
                uniqueStarts.add(start)
                i += MATCH_INDEX_COUNT
            }
            return uniqueStarts.toIntArray()
        }
    }
}
