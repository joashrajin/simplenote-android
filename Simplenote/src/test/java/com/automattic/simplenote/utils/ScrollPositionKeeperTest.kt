package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ScrollPositionKeeperTest {
    private lateinit var activity: Activity
    private lateinit var viewport: NestedScrollView
    private lateinit var content: View
    private lateinit var keeper: ScrollPositionKeeper
    private var saved: Int? = null
    private var isTakenOver = false

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        viewport = NestedScrollView(activity)
        content = FrameLayout(activity)
        content.minimumHeight = TALL
        viewport.addView(content)
        activity.setContentView(viewport)
        idle()
        keeper = ScrollPositionKeeper(viewport, { viewport.scrollTo(0, it) }, { isTakenOver }, { saved = it })
        keeper.listen()
    }

    @Test
    fun aScrollIsSaved() {
        viewport.scrollTo(0, 3000)

        assertEquals(3000, saved)
    }

    @Test
    fun aLayoutThatClampsThePositionDoesNotSaveIt() {
        viewport.scrollTo(0, 3000)

        setHeight(SHORT)

        assertEquals(range(), viewport.scrollY)
        assertEquals(3000, saved)
    }

    @Test
    fun aPositionIsAppliedOnceTheContentHasItsHeight() {
        setHeight(SHORT)

        keeper.restore(3000, waitsForContent = true)
        idle()
        assertEquals(range(), viewport.scrollY)
        assertEquals(null, saved)

        setHeight(TALL)

        assertEquals(3000, viewport.scrollY)
        assertEquals(null, saved)
    }

    @Test
    fun aScrollMadeWhileARestoreWaitsWins() {
        setHeight(SHORT)
        keeper.restore(3000, waitsForContent = true)

        viewport.scrollTo(0, 100)
        setHeight(TALL)

        assertEquals(100, viewport.scrollY)
        assertEquals(100, saved)
    }

    @Test
    fun aFindTakingOverEndsTheRestore() {
        setHeight(SHORT)
        keeper.restore(3000, waitsForContent = true)

        isTakenOver = true
        viewport.scrollTo(0, 0)
        setHeight(TALL)

        assertEquals(0, viewport.scrollY)
        assertEquals(null, saved)
    }

    @Test
    fun aRestoreThatNeverFitsIsGivenUp() {
        setHeight(SHORT)
        keeper.restore(3000, waitsForContent = true)
        idle()

        shadowOf(activity.mainLooper).idleFor(Duration.ofSeconds(6))
        val clamped = viewport.scrollY
        setHeight(TALL)

        assertEquals(clamped, viewport.scrollY)
    }

    @Test
    fun aStoppedKeeperNeitherSavesNorRestores() {
        setHeight(SHORT)
        keeper.restore(3000, waitsForContent = true)
        idle()

        keeper.stop()
        setHeight(TALL)
        viewport.scrollTo(0, 500)

        assertEquals(null, saved)
    }

    @Test
    fun aShorterWindowIsNoReasonToScrollAgain() {
        setHeight(SHORT)
        keeper.restore(3000, waitsForContent = true)
        idle()
        val clamped = viewport.scrollY

        viewport.layout(0, 0, viewport.width, viewport.height / 2)
        viewport.viewTreeObserver.dispatchOnPreDraw()
        idle()

        assertEquals(clamped, viewport.scrollY)
    }

    @Test
    fun aTouchOnThePreviewEndsARestore() {
        val page = WebView(activity)
        (content as FrameLayout).addView(page, FrameLayout.LayoutParams(MATCH, MATCH))
        PreviewFindViewport(page, viewport, {}, onTouched = keeper::cancel)
        setHeight(SHORT)
        keeper.restore(3000, waitsForContent = true)
        idle()
        val clamped = viewport.scrollY

        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 1f, 1f, 0)
        page.dispatchTouchEvent(event)
        event.recycle()
        setHeight(TALL)

        assertEquals(clamped, viewport.scrollY)
    }

    @Test
    fun aRestoreThatDoesNotWaitScrollsOnce() {
        setHeight(SHORT)
        keeper.restore(3000, waitsForContent = false)
        idle()
        val clamped = viewport.scrollY

        setHeight(TALL)

        assertEquals(clamped, viewport.scrollY)
        assertEquals(null, saved)
    }

    private fun range() = content.height - viewport.height

    private fun setHeight(height: Int) {
        content.minimumHeight = height
        content.requestLayout()
        idle()
        viewport.viewTreeObserver.dispatchOnPreDraw()
        idle()
    }

    private fun idle() = shadowOf(activity.mainLooper).idle()

    private companion object {
        const val TALL = 8000
        const val SHORT = 2000
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val ALLOW_BKS_V1 = "org.bouncycastle.bks.enable_v1"
        var previousBksSetting: String? = null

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
