package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [23, 35], qualifiers = "large-land")
class LargeLandscapeEditorPlaceholderAccessibilityTest {
    @Test
    fun placeholderIsExcludedWhileItsLabeledLogoRemainsAvailable() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.Theme_Simplestyle)
        controller.setup()

        try {
            val root = LayoutInflater.from(activity)
                .inflate(R.layout.fragment_note_editor, null) as ViewGroup
            activity.setContentView(root)

            val placeholder = root.findViewById<LinearLayout>(R.id.placeholder)
            placeholder.visibility = View.VISIBLE

            assertTrue(placeholder.isClickable)
            assertTrue(placeholder.isFocusable)
            assertFalse(placeholder.performClick())
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, placeholder.importantForAccessibility)
            assertFalse(placeholder.isImportantForAccessibility)

            val logo = placeholder.getChildAt(0) as ImageView
            assertEquals(activity.getString(R.string.logo), logo.contentDescription)
            assertTrue(logo.isImportantForAccessibility)

            val accessibleChildren = arrayListOf<View>()
            root.addChildrenForAccessibility(accessibleChildren)

            assertFalse(accessibleChildren.contains(placeholder))
            assertTrue(accessibleChildren.contains(logo))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
