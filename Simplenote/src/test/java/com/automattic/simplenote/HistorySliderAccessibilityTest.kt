package com.automattic.simplenote

import android.app.Application
import android.os.Build
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import androidx.fragment.app.FragmentActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [23, 35])
class HistorySliderAccessibilityTest {
    @Test
    fun revisionSliderHasANameAndRetainsItsAdjustmentSemantics() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        val activity = controller.setup().get()

        try {
            val sheet = HistoryBottomSheetDialog()
            sheet.show(activity.supportFragmentManager, Note("slider-note"))
            val revisions = (0 until 4).map { Note("slider-note") }
            sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(revisions))
            shadowOf(Looper.getMainLooper()).idle()
            val robot = HistorySheetRobot(sheet)
            robot.scroll(forward = false)
            robot.scroll(forward = false)

            val node = robot.accessibilityNode()

            assertEquals(2, robot.position)
            assertEquals(activity.getString(R.string.history), node.contentDescription)
            assertEquals(SeekBar::class.java.name, node.className)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                assertNotNull(node.rangeInfo)
                assertEquals(0f, node.rangeInfo.min)
                assertEquals(4f, node.rangeInfo.max)
                assertEquals(2f, node.rangeInfo.current)
                assertEquals(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, node.rangeInfo.type)
            } else {
                assertTrue(
                    node.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                )
                assertTrue(
                    node.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                )
            }
            robot.scroll(forward = true)
            assertEquals(3, robot.position)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
