package com.automattic.simplenote

import android.app.Application
import android.os.Build
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.NetworkChecker
import com.automattic.simplenote.viewmodels.HistoryBottomSheetViewModel
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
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
        val notesRepository = mock<NotesRepository> {
            onBlocking { getRevisions(any(), any()) }
                .doSuspendableAnswer { CompletableDeferred<RevisionsResult>().await() }
        }
        TestAccessibilityHostActivity.factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                HistoryBottomSheetViewModel(
                    notesRepository,
                    NetworkChecker { true },
                    extras.createSavedStateHandle(),
                ) as T
        }
        val controller = Robolectric.buildActivity(TestAccessibilityHostActivity::class.java)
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

    class TestAccessibilityHostActivity : FragmentActivity() {
        override val defaultViewModelProviderFactory: ViewModelProvider.Factory
            get() = factory

        companion object {
            lateinit var factory: ViewModelProvider.Factory
        }
    }
}
