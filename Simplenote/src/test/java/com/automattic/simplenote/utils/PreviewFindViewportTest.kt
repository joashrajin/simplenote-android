package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import com.automattic.simplenote.R
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PreviewFindViewportTest {
    private lateinit var activity: Activity
    private lateinit var viewport: NestedScrollView
    private lateinit var content: FrameLayout
    private lateinit var page: WebView
    private lateinit var under: View
    private lateinit var find: PreviewFindViewport
    private var saved: Int? = null

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        viewport = NestedScrollView(activity)
        content = FrameLayout(activity)
        page = WebView(activity)
        under = View(activity)
        content.addView(under, FrameLayout.LayoutParams(MATCH, MATCH))
        content.addView(page, FrameLayout.LayoutParams(MATCH, MATCH))
        // As tall as a page: the scroll view takes no height from its child's layout.
        content.minimumHeight = PAGE_HEIGHT
        viewport.addView(content)
        activity.setContentView(viewport)
        shadowOf(activity.mainLooper).idle()
        find = PreviewFindViewport(page, viewport, { saved = it }, listOf(under))
    }

    @Test
    fun aFindWithMatchesGivesThePageTheViewportsHeightAndPosition() {
        viewport.scrollTo(0, 3000)

        find.onFindResult(0, 2)

        assertFalse("the height changes before anything is drawn", find.onPreDraw())
        assertEquals(viewport.height, page.layoutParams.height)
        assertEquals(viewport.height, under.layoutParams.height)
        assertTrue(find.onPreDraw())
        assertEquals(0, viewport.scrollY)
        assertEquals(3000, page.scrollY)
        assertEquals(3000, saved)
    }

    @Test
    fun whileItScrollsItselfItsPositionIsTheSavedOne() {
        enterAt(3000)

        page.scrollTo(0, 4200)

        assertEquals(4200, saved)
    }

    @Test
    fun closingTheFindGivesTheHeightAndPositionBack() {
        enterAt(3000)
        page.scrollTo(0, 4200)

        find.exit()
        find.onPreDraw()

        assertFalse(find.isOn)
        assertEquals(MATCH, page.layoutParams.height)
        assertEquals(MATCH, under.layoutParams.height)
        assertEquals(4200, viewport.scrollY)
    }

    @Test
    fun aFindWithoutMatchesGivesTheHeightBack() {
        enterAt(3000)

        find.onFindResult(0, 0)
        find.onPreDraw()

        assertEquals(MATCH, page.layoutParams.height)
        assertEquals(3000, viewport.scrollY)
    }

    @Test
    fun aFindOpenedAgainBeforeTheCloseIsDrawnKeepsThePosition() {
        enterAt(3000)
        find.exit()

        find.onFindResult(0, 1)
        while (!find.onPreDraw()) Unit

        assertEquals(3000, page.scrollY)
        find.exit()
        find.onPreDraw()
        assertEquals(MATCH, page.layoutParams.height)
    }

    @Test
    fun theStepOffAndBackIsNotShownOnTheWay() {
        enterAt(3000)
        find.onFindResult(4, 9)

        find.stepOffAndBack()

        assertFalse(find.onFindResult(5, 9))
        assertTrue(find.onFindResult(4, 9))
        assertTrue("a step of the user's own shows", find.onFindResult(5, 9))
    }

    @Test
    fun aNewSearchEndsAHold() {
        enterAt(3000)
        find.onFindResult(4, 9)
        find.stepOffAndBack()

        find.onSearch()

        assertTrue(find.onFindResult(0, 2))
    }

    @Test
    fun aDragIsThePagesOnlyWhileItScrollsItself() {
        val inside = KeepingLayout()
        val outside = KeepingLayout()
        content.removeView(page)
        inside.addView(page)
        content.addView(inside)
        activity.setContentView(outside.also { (viewport.parent as ViewGroup).removeView(viewport) })
        outside.addView(viewport)
        shadowOf(activity.mainLooper).idle()

        touch()
        assertFalse(inside.isKept)

        find.onFindResult(0, 1)
        touch()

        assertTrue(inside.isKept)
        assertFalse("the pager above the outer scroll keeps its swipe", outside.isKept)
    }

    private inner class KeepingLayout : FrameLayout(activity) {
        var isKept = false

        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            isKept = disallowIntercept
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }
    }

    @Test
    fun aRemovedPreviewLeavesNoListenerWithTheWindow() {
        val observer = viewport.viewTreeObserver
        val before = preDrawListeners(observer)
        find.onFindResult(0, 1)
        assertEquals(before + 1, preDrawListeners(observer))
        (viewport.parent as ViewGroup).removeView(viewport)

        find.destroy()

        assertEquals(before, preDrawListeners(observer))
    }

    private fun preDrawListeners(observer: ViewTreeObserver): Int {
        val listeners: Any? = ReflectionHelpers.getField(observer, "mOnPreDrawListeners")
        return listeners?.let { ReflectionHelpers.callInstanceMethod<Int>(it, "size") } ?: 0
    }

    @Test
    fun theLayoutsPreviewIsNotTheScrollViewsOwnChild() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_Simplestyle)
        val root = activity.layoutInflater.inflate(R.layout.fragment_note_markdown, null) as ViewGroup

        // A scroll view measures its own child to any height, whatever height that child asks for.
        assertNotSame(root, root.findViewById<View>(R.id.markdown).parent)
    }

    private fun enterAt(scrollY: Int) {
        viewport.scrollTo(0, scrollY)
        find.onFindResult(0, 1)
        while (!find.onPreDraw()) Unit
    }

    private fun touch() {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 1f, 1f, 0)
        page.dispatchTouchEvent(event)
        event.recycle()
    }

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val PAGE_HEIGHT = 8000
        private const val ALLOW_BKS_V1 = "org.bouncycastle.bks.enable_v1"
        private var previousBksSetting: String? = null

        @BeforeClass
        @JvmStatic
        fun allowBksV1() {
            previousBksSetting = System.getProperty(ALLOW_BKS_V1)
            System.setProperty(ALLOW_BKS_V1, "true")
        }

        @AfterClass
        @JvmStatic
        fun restoreBksV1() {
            previousBksSetting?.let { System.setProperty(ALLOW_BKS_V1, it) }
                ?: System.clearProperty(ALLOW_BKS_V1)
        }
    }
}
