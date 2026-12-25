package com.automattic.simplenote.utils

import android.view.ViewTreeObserver
import androidx.core.widget.NestedScrollView

/**
 * Saves where [viewport] is scrolled to, and puts a saved position back. A layout that leaves less to scroll clamps
 * the position, as does restoring one before the content has its height, and neither is saved: only other scrolls are.
 */
class ScrollPositionKeeper(
    private val viewport: NestedScrollView,
    private val scroll: (Int) -> Unit,
    private val isTakenOver: () -> Boolean,
    private val save: (Int) -> Unit
) : ViewTreeObserver.OnPreDrawListener {
    // Where a restore is still on its way to.
    private var pending: Int? = null
    private var triedHeight = 0
    private var observer: ViewTreeObserver? = null
    private val giveUp = Runnable { cancel() }

    /** Where the view was last scrolled or restored to: a saved value can since have come from another view. */
    var lastPosition: Int? = null
        private set

    /** Starts saving. */
    fun listen() {
        viewport.setOnScrollChangeListener(
            NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, _ -> onScrolled(scrollY) }
        )
    }

    /**
     * Scrolls to [scrollY] now. With [waitsForContent], for a page that is still arriving, it does so again each time
     * the content grows, until it gets there or the user does anything.
     */
    fun restore(scrollY: Int, waitsForContent: Boolean) {
        cancel()
        pending = scrollY
        lastPosition = scrollY
        triedHeight = contentHeight()
        if (waitsForContent) {
            observer = viewport.viewTreeObserver.also { it.addOnPreDrawListener(this) }
        }
        viewport.postDelayed(giveUp, GIVE_UP_MILLIS)
        scroll(scrollY)
    }

    fun cancel() {
        pending = null
        viewport.removeCallbacks(giveUp)
        observer?.let { (if (it.isAlive) it else viewport.viewTreeObserver).removeOnPreDrawListener(this) }
        observer = null
    }

    /** Stops saving, and any restore. */
    fun stop() {
        viewport.setOnScrollChangeListener(null as NestedScrollView.OnScrollChangeListener?)
        cancel()
        // Ends a running fling, which would go on in the next note.
        viewport.fling(0)
    }

    override fun onPreDraw(): Boolean {
        val target = pending ?: return true
        val height = contentHeight()
        if (isTakenOver() || viewport.scrollY == target) {
            cancel()
        } else if (height > triedHeight) {
            // Only growing content is a reason to try again: a shorter window also leaves more to scroll.
            triedHeight = height
            scroll(target)
        }
        return true
    }

    private fun onScrolled(scrollY: Int) {
        val target = pending
        // The restore's own scroll, short of its target while the content is.
        if (target != null && scrollY == minOf(target, range())) {
            if (scrollY == target) {
                cancel()
            }
            return
        }
        cancel()
        if (!viewport.isInLayout && !isTakenOver()) {
            lastPosition = scrollY
            save(scrollY)
        }
    }

    private fun contentHeight(): Int = viewport.getChildAt(0)?.height ?: 0

    private fun range(): Int {
        val content = viewport.getChildAt(0) ?: return 0
        return (content.height + viewport.paddingTop + viewport.paddingBottom - viewport.height).coerceAtLeast(0)
    }

    private companion object {
        // Long enough for a long note's page to arrive; later growth is the user's typing, not to be jumped from.
        const val GIVE_UP_MILLIS = 5_000L
    }
}
