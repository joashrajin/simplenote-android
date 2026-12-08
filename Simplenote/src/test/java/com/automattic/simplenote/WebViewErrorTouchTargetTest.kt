package com.automattic.simplenote

import android.app.Application
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebViewErrorTouchTargetTest {
    @Test
    fun recoveryActionMeetsMinimumTouchTargetHeight() {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_Simplestyle,
        )
        val root = LayoutInflater.from(context).inflate(R.layout.fragment_note_error, null)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 360, 640)

        val button = root.findViewById<View>(R.id.button)
        val minimum = context.resources.getDimensionPixelSize(R.dimen.minimum_target)
        assertTrue(
            "WebView recovery action must be at least ${minimum}px tall",
            button.measuredHeight >= minimum,
        )
    }
}
