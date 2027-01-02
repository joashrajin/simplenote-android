package com.automattic.simplenote

import android.app.Application
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.automattic.simplenote.utils.AccessibilityUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DrawerEditActionAccessibilityTest {
    private fun inflateEditAction(): View {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Style_Default)
        return LayoutInflater.from(context).inflate(R.layout.drawer_action_edit, null)
            .findViewById(R.id.edit)
    }

    @Test
    fun editActionDeclares48dpMinimumTouchTarget() {
        val edit = inflateEditAction()
        val resources = edit.resources
        val minimumTarget = resources.getDimensionPixelSize(R.dimen.minimum_target)

        assertTrue(edit.isClickable)
        assertTrue(edit.isFocusable)
        assertEquals(minimumTarget, edit.minimumHeight)
        assertEquals(minimumTarget, edit.minimumWidth)
    }

    @Test
    fun editActionMeasuresAtLeast48dpInBothDimensions() {
        val edit = inflateEditAction()
        val minimumTarget = edit.resources.getDimensionPixelSize(R.dimen.minimum_target)

        edit.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )

        assertTrue("measuredWidth ${edit.measuredWidth}", edit.measuredWidth >= minimumTarget)
        assertTrue("measuredHeight ${edit.measuredHeight}", edit.measuredHeight >= minimumTarget)
    }

    @Test
    @Config(qualifiers = "de")
    fun editActionKeepsATranslatedLabel() {
        assertEquals("Schlagwörter bearbeiten", inflateEditAction().contentDescription?.toString())
    }

    @Test
    fun editActionAnnouncesEditTagsAndReportsButtonRole() {
        val edit = inflateEditAction()
        AccessibilityUtils.setButtonRole(edit)

        val info = AccessibilityNodeInfoCompat.obtain()
        ViewCompat.onInitializeAccessibilityNodeInfo(edit, info)

        assertEquals(edit.context.getString(R.string.edit_tags), edit.contentDescription?.toString())
        assertEquals(Button::class.java.name, info.className?.toString())
    }
}
