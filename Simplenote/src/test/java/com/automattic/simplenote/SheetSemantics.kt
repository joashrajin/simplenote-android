package com.automattic.simplenote

import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.children
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.CoordinatesProvider
import androidx.test.espresso.action.GeneralSwipeAction
import androidx.test.espresso.action.Press
import androidx.test.espresso.action.Swipe
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import org.hamcrest.Matcher
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/*
 * Reads and taps what a sheet drew with Compose, through its views, so that tests need no Compose rule. The sheet
 * is drawn as in the app, by Compose's own clock, so every read first runs the frames the looper is waiting for.
 */

private const val FRAMES_MILLIS = 100L
private const val DRAG_START = 0.1f
private const val DRAG_END = 0.9f

/**
 * A History sheet that is still loading spins for as long as it is up, and Robolectric draws each next frame at once,
 * so idling the main looper would never end. With the system's animations off the spinner holds still. Call this before
 * the sheet is shown.
 */
internal fun holdSheetAnimations() {
    Settings.Global.putFloat(
        ApplicationProvider.getApplicationContext<Context>().contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        0f,
    )
}

internal fun idleSheet() {
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAMES_MILLIS))
}

/** The nodes drawn under [view]. Merged, each one is what TalkBack stops at. */
internal fun semanticsNodes(view: View): List<SemanticsNode> {
    idleSheet()
    return semanticsNodesNow(view)
}

internal fun semanticsNodesNow(view: View): List<SemanticsNode> = composeRoots(view).flatMap {
    // Without a window drawing it, a scroll is not laid out until something asks
    it.measureAndLayoutForTest()
    it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
}

private fun composeRoots(view: View): List<ViewRootForTest> = when (view) {
    is ViewRootForTest -> listOf(view)
    is ViewGroup -> view.children.flatMap(::composeRoots).toList()
    else -> emptyList()
}

internal fun SemanticsNode.sheetTag(): String? = config.getOrNull(SemanticsProperties.TestTag)

internal fun SemanticsNode.sheetTexts(): List<String> =
    config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

internal fun SemanticsNode.isSheetHeading(): Boolean = config.contains(SemanticsProperties.Heading)

/** Drags a finger over the part of the sheet that is on screen, and waits for the sheet to come to rest. */
internal fun dragSheet(up: Boolean) {
    val bottom = CoordinatesProvider { visiblePoint(it, DRAG_END) }
    val top = CoordinatesProvider { visiblePoint(it, DRAG_START) }
    val swipe = GeneralSwipeAction(Swipe.FAST, if (up) bottom else top, if (up) top else bottom, Press.FINGER)
    // A sheet at half height is mostly below the window, which Espresso's own swipes refuse.
    val action = object : ViewAction by swipe {
        override fun getConstraints(): Matcher<View> = isDisplayed()
    }
    onView(withId(com.google.android.material.R.id.design_bottom_sheet)).inRoot(isDialog()).perform(action)
    repeat(20) { idleSheet() }
}

private fun visiblePoint(view: View, fromTop: Float): FloatArray {
    val visible = Rect().also(view::getGlobalVisibleRect)
    return floatArrayOf(visible.exactCenterX(), visible.top + visible.height() * fromTop)
}

internal fun SemanticsNode.sheetClick() {
    config[SemanticsActions.OnClick].action!!.invoke()
    idleSheet()
}
