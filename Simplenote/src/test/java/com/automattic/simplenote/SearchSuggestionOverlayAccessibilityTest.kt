package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [23, 35])
class SearchSuggestionOverlayAccessibilityTest {
    @Test
    fun overlayIsExcludedWhileSuggestionDescendantsRemainAvailable() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.Theme_Simplestyle)
        controller.setup()

        try {
            val root = LayoutInflater.from(activity).inflate(R.layout.fragment_notes_list, null) as ViewGroup
            val chipStrip = root.findViewById<ViewGroup>(R.id.search_chip_strip)
            val chipScroll = root.findViewById<ViewGroup>(R.id.search_chip_scroll)
            val chipGroup = root.findViewById<ViewGroup>(R.id.search_chip_group)
            val noteList = root.findViewById<View>(android.R.id.list)
            val chip = TextView(activity).apply {
                contentDescription = "tag:work"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }

            activity.setContentView(root)
            chipStrip.visibility = View.VISIBLE
            chipGroup.addView(chip)
            root.measure(
                View.MeasureSpec.makeMeasureSpec(1_000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2_000, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, 1_000, 2_000)

            val rootChildren = arrayListOf<View>()
            root.addChildrenForAccessibility(rootChildren)
            val chipChildren = arrayListOf<View>()
            chipGroup.addChildrenForAccessibility(chipChildren)

            assertTrue(chip.isImportantForAccessibility)
            assertTrue(rootChildren.contains(chipScroll))
            assertTrue(chipChildren.contains(chip))
            assertTrue(noteList.visibility == View.VISIBLE)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
