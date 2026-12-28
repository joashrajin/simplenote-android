package com.automattic.simplenote

import android.app.Application
import android.os.Build
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.fragment.app.FragmentActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.DateTimeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [23, 35])
class HistorySliderAccessibilityTest {
    @Test
    fun revisionSliderHasANameAndRetainsItsAdjustmentSemantics() {
        holdSheetAnimations()
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        val activity = controller.setup().get()

        try {
            val sheet = HistoryBottomSheetDialog()
            sheet.show(activity.supportFragmentManager, Note("slider-note"))
            val revisions = (0 until 4).map { day ->
                Note("slider-note").apply {
                    modificationDate = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, day - 10) }
                }
            }
            sheet.onRevisionsResult(sheet.beginRevisionsRequest(), RevisionsResult.Success(revisions))
            shadowOf(Looper.getMainLooper()).idle()
            val robot = HistorySheetRobot(sheet)
            robot.scroll(forward = false)
            robot.scroll(forward = false)

            val node = robot.accessibilityNode()

            assertEquals(2, robot.position)
            // TalkBack stops at every node with something to read, so the name has to be on the slider's own
            val name = activity.getString(R.string.history)
            val named = robot.accessibilityTree().filter {
                it.text?.toString() == name || it.contentDescription?.toString() == name
            }
            assertEquals(listOf(SeekBar::class.java.name), named.map { it.className.toString() })
            assertEquals(dateOf(activity, revisions[2]), stateDescription(named.single()))
            assertEquals(SeekBar::class.java.name, node.className)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                assertNotNull(node.rangeInfo)
                assertEquals(0f, node.rangeInfo.min)
                assertEquals(4f, node.rangeInfo.max)
                assertEquals(2f, node.rangeInfo.current)
            } else {
                assertTrue(
                    node.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                )
                assertTrue(
                    node.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                )
            }
            assertEquals(dateOf(activity, revisions[2]), stateDescription(node))
            robot.scroll(forward = true)
            assertEquals(3, robot.position)
            assertEquals(dateOf(activity, revisions[3]), stateDescription(robot.accessibilityNode()))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun dateOf(activity: FragmentActivity, note: Note): String =
        DateTimeUtils.getDateTextString(activity, note.modificationDate)

    private fun stateDescription(node: AccessibilityNodeInfo): String? =
        AccessibilityNodeInfoCompat.wrap(node).stateDescription?.toString()
}
