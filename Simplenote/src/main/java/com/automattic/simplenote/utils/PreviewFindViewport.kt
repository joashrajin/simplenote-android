package com.automattic.simplenote.utils

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.webkit.WebView
import androidx.annotation.VisibleForTesting
import androidx.core.widget.NestedScrollView

/**
 * Lets a preview's WebView scroll itself while a find in it has matches. The WebView is otherwise as tall as its page
 * inside [viewport], so it has nowhere to scroll to a match. Here it takes the viewport's height, as does anything in
 * [alsoSized] that would leave the viewport something to scroll, and the position moves from the one scroll to the
 * other and back before a frame is drawn. Widths stay, so no line wraps anew.
 */
class PreviewFindViewport(
    private val page: WebView,
    private val viewport: NestedScrollView,
    private val onPageScrolled: (Int) -> Unit,
    alsoSized: List<View> = emptyList(),
    private val onTouched: () -> Unit = {}
) : ViewTreeObserver.OnPreDrawListener {
    var isOn = false
        private set

    private val sized = listOf<View>(page) + alsoSized
    private var fullHeights = emptyList<Int>()
    private var matchCount = 0
    private var activeMatch = 0
    private var isNewSearch = false

    // The match being stepped off and back to, whose neighbour the bar is not to show meanwhile.
    private var heldFor: Int? = null
    private var startAt: Int? = null
    private var returnTo: Int? = null
    private var shownWidth = 0
    private var shownHeight = 0
    // A detached view has another observer than the one the listener went to.
    private var observer: ViewTreeObserver? = null

    init {
        handleTouches()
        page.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            if (isOn && startAt == null) {
                onPageScrolled(scrollY)
            }
        }
    }

    /** A drag is the page's while it scrolls itself: the outer scroll takes it, with nowhere to take it to. */
    @SuppressLint("ClickableViewAccessibility")
    private fun handleTouches() {
        page.setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                onTouched()
                if (isOn) {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    // Only the outer scroll: a sideways swipe is still the pager's.
                    viewport.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            false
        }
    }

    /** A find for a query, rather than a step to the next match, is about to run. */
    fun onSearch() {
        isNewSearch = true
        heldFor = null
    }

    /** Returns whether the bar should show this result. */
    fun onFindResult(active: Int, total: Int): Boolean {
        val held = heldFor
        if (held != null && active != held && total == matchCount) {
            return false
        }
        heldFor = null
        activeMatch = active
        matchCount = total
        when {
            total == 0 -> exit()
            !isOn -> enter()
            // WebView may keep the match of a longer or shorter query where it was, out of view.
            isNewSearch && startAt == null -> showActiveMatch()
        }
        isNewSearch = false
        return true
    }

    /** Without [keepPosition], as when the page is about to show another note, no position is carried over. */
    fun exit(keepPosition: Boolean = true) {
        if (isOn) {
            leave()
        }
        if (!keepPosition) {
            returnTo = null
            page.scrollTo(0, 0)
        }
    }

    private fun leave() {
        returnTo = startAt ?: page.scrollY
        startAt = null
        isOn = false
        // Stops a fling, which would go on moving the page after its position was taken.
        page.flingScroll(0, 0)
        page.isVerticalScrollBarEnabled = false
        sized.zip(fullHeights).forEach { (view, height) -> setHeight(view, height) }
    }

    fun destroy() {
        stopListening()
        page.setOnScrollChangeListener(null)
        page.setOnTouchListener(null)
        isOn = false
    }

    private fun enter() {
        if (isOn) {
            return
        }
        // Back on before the last close was drawn, the page still has its own position.
        startAt = if (returnTo != null) page.scrollY else viewport.scrollY + page.scrollY
        if (returnTo == null) {
            fullHeights = sized.map { it.layoutParams.height }
        }
        returnTo = null
        isOn = true
        shownWidth = 0
        shownHeight = 0
        page.isVerticalScrollBarEnabled = true
        if (observer == null) {
            observer = viewport.viewTreeObserver.also { it.addOnPreDrawListener(this) }
        }
        page.requestLayout()
        viewport.invalidate()
    }

    override fun onPreDraw(): Boolean {
        if (!isOn) {
            returnTo?.let {
                viewport.scrollTo(0, it)
                // What the outer scroll can't reach, the page keeps, as it did before the find.
                page.scrollTo(0, (it - viewport.scrollY).coerceAtLeast(0))
            }
            returnTo = null
            stopListening()
            return true
        }
        val height = viewport.height - viewport.paddingTop - viewport.paddingBottom
        if (height <= 0) {
            return true
        }
        val others = sized.filter { it.layoutParams.height != height }
        if (others.isNotEmpty()) {
            others.forEach { setHeight(it, height) }
            return false
        }
        val start = startAt
        if (start != null) {
            startAt = null
            viewport.scrollTo(0, 0)
            page.scrollTo(0, start)
            onPageScrolled(page.scrollY)
        }
        // A new width moves the match, and a lower window can cover it.
        val hasMoved = start != null || page.width != shownWidth || page.height < shownHeight
        shownWidth = page.width
        shownHeight = page.height
        if (hasMoved) {
            showActiveMatch()
        }
        return true
    }

    /**
     * Once the page is drawn at its new size, steps off the active match and back, which scrolls to it. The first
     * post waits for this frame: asked before it, the page may answer while still as tall as before.
     */
    private fun showActiveMatch() {
        page.post {
            page.postVisualStateCallback(
                0,
                object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (isOn) {
                            stepOffAndBack()
                        }
                    }
                }
            )
        }
    }

    @VisibleForTesting
    internal fun stepOffAndBack() {
        if (matchCount > 1) {
            heldFor = activeMatch
            page.findNext(true)
            page.findNext(false)
        } else {
            page.findNext(true)
        }
    }

    private fun setHeight(view: View, height: Int) {
        view.layoutParams = view.layoutParams.also { it.height = height }
    }

    private fun stopListening() {
        observer?.let {
            // One taken before the view was attached has since handed its listeners to the window's.
            (if (it.isAlive) it else viewport.viewTreeObserver).removeOnPreDrawListener(this)
        }
        observer = null
    }
}
