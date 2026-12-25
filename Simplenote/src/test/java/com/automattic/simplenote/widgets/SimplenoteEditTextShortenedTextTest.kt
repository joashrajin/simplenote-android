package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Text that has become shorter must not leave anything behind that still points past its end. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [27], qualifiers = "w384dp-h832dp-420dpi")
class SimplenoteEditTextShortenedTextTest {
    private val app: Context = ApplicationProvider.getApplicationContext()

    /** Android 8 keeps a list of blocks to draw every time, and drawing threw for a number left there for one gone. */
    @Test
    fun drawsAfterALineIsInsertedBeforeACheckbox() {
        val editor = openedChecklist()
        draw(editor)

        editor.text.insert(editor.text.indexOf("item 6") - 2, "new line\n")
        shadowOf(Looper.getMainLooper()).idle()
        draw(editor)
    }

    @Test
    fun aTapOnACheckboxThatIsDeletedRightAfterDoesNotThrow() {
        val editor = openedChecklist()
        val box = editor.text.getSpans(0, editor.text.length, CheckableSpan::class.java).last()

        box.onClick(editor)
        editor.text.delete(5, editor.text.length)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("Title", editor.text.toString())
    }

    private fun openedChecklist(): SimplenoteEditText {
        val controller = Robolectric.buildActivity(Activity::class.java)
        controller.get().setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val editor = SimplenoteEditText(controller.get())
        controller.get().setContentView(editor, FrameLayout.LayoutParams(1080, 1600))
        editor.setText("Title\n" + (1..10).joinToString("\n") { "- [ ] item $it" })
        // Laid out before the icons come, as an open note is, so each of them splits its blocks.
        shadowOf(Looper.getMainLooper()).idle()
        editor.processChecklists()
        shadowOf(Looper.getMainLooper()).idle()
        return editor
    }

    /** Robolectric draws in software, so the hardware canvas of Android 8 is made by hand. */
    private fun draw(editor: SimplenoteEditText) {
        val node = Class.forName("android.view.RenderNode")
        val int = Int::class.javaPrimitiveType
        val frame = node.getDeclaredMethod("create", String::class.java, View::class.java).invoke(null, "frame", null)
        node.getDeclaredMethod("setLeftTopRightBottom", int, int, int, int)
            .invoke(frame, 0, 0, editor.width, editor.height)
        val canvas = node.getDeclaredMethod("start", int, int).invoke(frame, editor.width, editor.height) as Canvas
        editor.draw(canvas)
        node.getDeclaredMethod("end", Class.forName("android.view.DisplayListCanvas")).invoke(frame, canvas)
    }
}
