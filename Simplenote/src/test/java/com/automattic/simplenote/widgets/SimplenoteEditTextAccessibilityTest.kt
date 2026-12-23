package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.text.SpannableStringBuilder
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CheckBox
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.customview.widget.ExploreByTouchHelper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextAccessibilityTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))

    @Test
    fun plainNoteExposesNoVirtualChecklistNodes() {
        val editText = createLaidOutEditText("Plain note without checklists")
        val helper = requireHelper(editText)
        val virtualIds = mutableListOf<Int>()

        helper.getVisibleVirtualViews(virtualIds)

        assertTrue(virtualIds.isEmpty())
    }

    @Test
    fun checklistItemsExposeCheckedStateLabelsAndBounds() {
        val editText = createLaidOutEditText(
            listOf("Header", "- [ ] Buy milk", "- [x] Ship release", "- [ ] ")
        )
        val provider = requireNotNull(editText.accessibilityNodeProvider)
        val helper = requireHelper(editText)
        val virtualIds = mutableListOf<Int>()

        helper.getVisibleVirtualViews(virtualIds)

        assertEquals(3, virtualIds.size)

        val firstNode = requireNotNull(provider.createAccessibilityNodeInfo(virtualIds[0]))
        val secondNode = requireNotNull(provider.createAccessibilityNodeInfo(virtualIds[1]))
        val thirdNode = requireNotNull(provider.createAccessibilityNodeInfo(virtualIds[2]))

        assertEquals(CheckBox::class.java.name, firstNode.className)
        assertTrue(firstNode.isCheckable)
        @Suppress("DEPRECATION")
        assertFalse(firstNode.isChecked)
        assertEquals("Buy milk", firstNode.contentDescription)
        assertTrue(firstNode.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        assertNonEmptyBounds(firstNode)

        assertTrue(secondNode.isCheckable)
        @Suppress("DEPRECATION")
        assertTrue(secondNode.isChecked)
        assertEquals("Ship release", secondNode.contentDescription)
        assertNonEmptyBounds(secondNode)

        @Suppress("DEPRECATION")
        assertFalse(thirdNode.isChecked)
        assertEquals(context.getString(R.string.checklist_item_empty), thirdNode.contentDescription)
        assertNonEmptyBounds(thirdNode)
    }

    @Test
    fun performingClickOnVirtualCheckboxTogglesStateAndNotifiesListener() {
        val editText = createLaidOutEditText("- [ ] Buy milk")
        val provider = requireNotNull(editText.accessibilityNodeProvider)
        val helper = requireHelper(editText)
        val virtualIds = mutableListOf<Int>()
        helper.getVisibleVirtualViews(virtualIds)
        val itemId = virtualIds.single()

        var toggledCount = 0
        editText.setOnCheckboxToggledListener { toggledCount++ }

        assertTrue(provider.performAction(itemId, AccessibilityNodeInfo.ACTION_CLICK, null))
        shadowOf(Looper.getMainLooper()).idle()

        val updatedNode = requireNotNull(provider.createAccessibilityNodeInfo(itemId))
        @Suppress("DEPRECATION")
        assertTrue(updatedNode.isChecked)
        assertEquals("- [x] Buy milk", editText.plainTextContent)
        assertEquals(1, toggledCount)
    }

    @Test
    fun disabledEditorDoesNotToggleVirtualCheckbox() {
        val editText = createLaidOutEditText("- [ ] Buy milk")
        editText.isEnabled = false
        val provider = requireNotNull(editText.accessibilityNodeProvider)
        val helper = requireHelper(editText)
        val virtualIds = mutableListOf<Int>()
        helper.getVisibleVirtualViews(virtualIds)
        val itemId = virtualIds.single()

        assertFalse(provider.performAction(itemId, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals("- [ ] Buy milk", editText.plainTextContent)
    }

    @Test
    fun hitTestingFindsVirtualCheckboxAtRenderedBounds() {
        val editText = createLaidOutEditText("- [ ] Buy milk")
        val provider = requireNotNull(editText.accessibilityNodeProvider)
        val helper = requireHelper(editText)
        val virtualIds = mutableListOf<Int>()
        helper.getVisibleVirtualViews(virtualIds)
        val itemId = virtualIds.single()

        val bounds = Rect()
        @Suppress("DEPRECATION")
        requireNotNull(provider.createAccessibilityNodeInfo(itemId)).getBoundsInParent(bounds)

        assertEquals(itemId, helper.getVirtualViewAt(bounds.centerX().toFloat(), bounds.centerY().toFloat()))
        assertEquals(ExploreByTouchHelper.INVALID_ID, helper.getVirtualViewAt(-10f, -10f))
    }

    @Test
    fun focusingTheEditorKeepsKeyboardFocusOnTheTextAndOffTheCheckboxes() {
        val editText = attachedEditText(listOf("- [ ] Buy milk", "- [ ] Ship release"))
        val provider = requireNotNull(editText.accessibilityNodeProvider)
        val helper = requireHelper(editText)
        val virtualIds = mutableListOf<Int>()
        helper.getVisibleVirtualViews(virtualIds)
        assertEquals(2, virtualIds.size)

        assertTrue(editText.requestFocus())
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(editText.isFocused)
        assertEquals(ExploreByTouchHelper.INVALID_ID, helper.keyboardFocusedVirtualViewId)
        for (id in virtualIds) {
            assertFalse(requireNotNull(provider.createAccessibilityNodeInfo(id)).isFocused)
        }
    }

    @Test
    fun regainingFocusAfterAnotherViewKeepsKeyboardFocusOffTheCheckboxes() {
        val editText = attachedEditText(listOf("- [ ] Buy milk"))
        val other = (editText.parent as ViewGroup).getChildAt(0)
        val helper = requireHelper(editText)

        assertTrue(editText.requestFocus())
        assertTrue(other.requestFocus())
        assertTrue(editText.requestFocus(View.FOCUS_DOWN))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(ExploreByTouchHelper.INVALID_ID, helper.keyboardFocusedVirtualViewId)
    }

    private fun createLaidOutEditText(content: String): SimplenoteEditText {
        return createLaidOutEditText(listOf(content))
    }

    private fun checklistText(lines: List<String>): SpannableStringBuilder {
        val builder = SpannableStringBuilder()
        lines.forEachIndexed { index, line ->
            if (index > 0) builder.append('\n')
            val lineEditText = SimplenoteEditText(context).apply {
                setText(line)
                processChecklists()
                // processChecklists posts its icon window update, so the looper has to run it before the text is read.
                shadowOf(Looper.getMainLooper()).idle()
            }
            builder.append(lineEditText.text ?: "")
        }
        return builder
    }

    private fun attachedEditText(lines: List<String>): SimplenoteEditText {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)
        // A focusable view ahead of the editor, so focus can leave the editor and come back.
        root.addView(
            View(activity).apply {
                isFocusable = true
                isFocusableInTouchMode = true
            },
            FrameLayout.LayoutParams(1, 1)
        )
        val editText = SimplenoteEditText(ContextThemeWrapper(activity, ThemeUtils.getStyle(app))).apply {
            setText(checklistText(lines))
        }
        root.addView(editText, FrameLayout.LayoutParams(400, FrameLayout.LayoutParams.WRAP_CONTENT))
        shadowOf(Looper.getMainLooper()).idle()
        return editText
    }

    private fun createLaidOutEditText(lines: List<String>): SimplenoteEditText {
        val builder = checklistText(lines)
        return SimplenoteEditText(context).apply {
            layoutParams = ViewGroup.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT)
            setText(builder)
            measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
            )
            layout(0, 0, measuredWidth, measuredHeight)
        }
    }

    private fun requireHelper(editText: SimplenoteEditText): ChecklistAccessibilityHelper {
        val delegate = ViewCompat.getAccessibilityDelegate(editText)
        assertNotNull(delegate)
        return delegate as ChecklistAccessibilityHelper
    }

    private fun assertNonEmptyBounds(node: AccessibilityNodeInfo) {
        val bounds = Rect()
        @Suppress("DEPRECATION")
        node.getBoundsInParent(bounds)
        assertTrue("Expected non-empty bounds, got $bounds", bounds.width() > 0 && bounds.height() > 0)
    }
}
