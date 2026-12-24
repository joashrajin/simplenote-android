package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Up to Android 8.1 a reflow of part of a layout drops the line spacing of its last line, and every icon the window
 * adds reflows the paragraph of its checklist, so the layout is rebuilt there. Newer versions need no rebuild.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [27])
class SimplenoteEditTextChecklistIconWindowLegacyTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))

    @Test
    fun movingTheIconWindowRebuildsTheLayoutToRestoreTheLineSpacing() {
        val scroll = NestedScrollView(context)
        val editor = CountingEditText(context).withIconWindow()
        editor.setText((0 until 100).joinToString("\n") { "- [ ] item $it" })
        scroll.addView(editor)
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)
        )
        scroll.layout(0, 0, 400, 200)
        editor.processChecklists()
        shadowOf(Looper.getMainLooper()).idle()
        val rebuilds = editor.fixLineSpacingCount

        scroll.scrollTo(0, editor.height - scroll.height)
        editor.updateChecklistIconWindow()

        assertTrue("Expected a rebuild after icons were added", editor.fixLineSpacingCount > rebuilds)
    }

    private class CountingEditText(context: Context) : SimplenoteEditText(context) {
        var fixLineSpacingCount = 0
            private set

        override fun fixLineSpacing() {
            fixLineSpacingCount++
            super.fixLineSpacing()
        }
    }
}
