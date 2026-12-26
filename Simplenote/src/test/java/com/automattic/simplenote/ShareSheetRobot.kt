package com.automattic.simplenote

import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.swipeDown
import androidx.test.espresso.action.ViewActions.swipeUp
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** What can be tapped on the share sheet. */
enum class ShareRow { COPY_LINK, OPEN_LINK, COLLABORATE, PUBLISH, UNPUBLISH, WORDPRESS, OTHER }

/** The only part of the share sheet tests that knows how the sheet is built. */
class ShareSheetRobot(private val sheet: ShareBottomSheetDialog) {
    /** Null when the sheet shows no published link. */
    val publishedUrl: String?
        get() {
            idle()
            val container = view(R.id.share_published_link_container)
            val url = view(R.id.share_published_url) as TextView
            return url.text.toString().takeIf { container.visibility == View.VISIBLE }
        }

    fun isShown(row: ShareRow): Boolean {
        idle()
        var view: View? = view(row)
        while (view != null && view.visibility == View.VISIBLE) {
            view = view.parent as? View
        }
        return view == null
    }

    /** The rows on the sheet, in the order they are read. */
    fun rows(): List<ShareRow> = ShareRow.values().filter(::isShown)
        .sortedWith(compareBy({ location(it)[1] }, { location(it)[0] }))

    fun tap(row: ShareRow) {
        assertTrue("$row is not on the sheet", isShown(row))
        view(row).performClick()
    }

    fun top(row: ShareRow): Int {
        idle()
        return location(row)[1]
    }

    /** Scrolls to the row and checks that all of it, with all of its label, is on screen. */
    fun assertReachable(row: ShareRow) {
        assertTrue("$row is not on the sheet", isShown(row))
        val view = view(row)
        view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
        idle()

        if (view is TextView && view.text.isNotEmpty()) {
            val needed = view.layout.height + view.compoundPaddingTop + view.compoundPaddingBottom
            assertTrue("$row needs $needed px and has ${view.height}", view.height >= needed)
        }
        val visible = Rect()
        assertTrue("$row is off screen", view.getGlobalVisibleRect(visible))
        assertEquals("$row is cut off", view.height, visible.height())
        assertTrue("$row ends below the window", visible.bottom <= sheet.requireDialog().window!!.decorView.height)
    }

    fun dragUp() = drag(swipeUp())

    fun dragDown() = drag(swipeDown())

    private fun drag(action: ViewAction) {
        onView(withId(com.google.android.material.R.id.design_bottom_sheet)).inRoot(isDialog()).perform(action)
        repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
    }

    private fun location(row: ShareRow) = IntArray(2).also(view(row)::getLocationOnScreen)

    private fun view(row: ShareRow): View = view(
        when (row) {
            ShareRow.COPY_LINK -> R.id.share_copy_link_button
            ShareRow.OPEN_LINK -> R.id.share_open_link_button
            ShareRow.COLLABORATE -> R.id.share_collaborate_button
            ShareRow.PUBLISH -> R.id.share_publish_button
            ShareRow.UNPUBLISH -> R.id.share_unpublish_button
            ShareRow.WORDPRESS -> R.id.share_wp_post
            ShareRow.OTHER -> R.id.share_other_button
        },
    )

    private fun view(id: Int): View = sheet.requireDialog().findViewById(id)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
