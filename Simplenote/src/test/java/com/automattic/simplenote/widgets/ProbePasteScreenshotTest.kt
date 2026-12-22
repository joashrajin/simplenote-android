package com.automattic.simplenote.widgets

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.Parcel
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.view.View
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.ThemeUtils
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [23, 29, 35], qualifiers = "w360dp-h640dp-xhdpi")
class ProbePasteScreenshotTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun line() = run("line", "Shopping\n- [ ] milk\n- [ ] eggs", 9, 15, 16)

    @Test
    fun lineWithBreak() = run("lineWithBreak", "Shopping\n- [ ] milk\n- [ ] eggs", 9, 16, 16)

    @Test
    fun twoLines() = run("twoLines", "Shopping\n- [ ] milk\n- [ ] tea\n- [ ] eggs", 9, 21, 22)

    @Test
    fun wholeNote() = run("wholeNote", "- [ ] milk\n- [ ] eggs", 0, 13, 0)

    private fun run(name: String, content: String, from: Int, to: Int, box: Int) {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(ThemeUtils.getStyle(app))
        controller.setup()
        val scroll = activity.layoutInflater.inflate(R.layout.fragment_note_editor, null) as NestedScrollView
        val editor = scroll.findViewById<SimplenoteEditText>(R.id.note_content)
        editor.setText(content)
        activity.setContentView(scroll, FrameLayout.LayoutParams(720, 420))
        editor.processChecklistsOutsideUndoHistory()
        val typing = ChecklistTyping(editor)
        editor.addOnSelectionChangedListener { _, selEnd -> typing.cursorPosition = selEnd }
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) =
                typing.onTextChanged(this, start, count)
            override fun afterTextChanged(editable: Editable) = typing.afterTextChanged(editable)
        })
        editor.requestFocus()
        idle()
        report(name, "start", editor, scroll)
        editor.setSelection(from, to)
        editor.onTextContextMenuItem(android.R.id.copy)
        val clipboard = app.getSystemService(Application.CLIPBOARD_SERVICE) as ClipboardManager
        val parcel = Parcel.obtain()
        clipboard.primaryClip!!.writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        clipboard.setPrimaryClip(ClipData.CREATOR.createFromParcel(parcel))
        editor.setSelection(box, box + 1)
        editor.onTextContextMenuItem(android.R.id.paste)
        report(name, "pasted, before idle", editor, null)
        idle()
        report(name, "pasted", editor, scroll)
        editor.onTextContextMenuItem(android.R.id.undo)
        idle()
        report(name, "undone", editor, scroll)
        editor.onTextContextMenuItem(android.R.id.redo)
        idle()
        report(name, "redone", editor, scroll)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun report(name: String, step: String, editor: SimplenoteEditText, view: View?) {
        val sdk = android.os.Build.VERSION.SDK_INT
        val text = editor.text!!
        fun ranges(type: Class<*>) = text.getSpans(0, text.length, type).map { text.getSpanStart(it) to text.getSpanEnd(it) }
        val shown = text.toString().replace("\n", "\\n").replace("\u00a0", "_")
        val saved = editor.plainTextContent.replace("\n", "\\n").replace("\u00a0", "_")
        println("PROBE $sdk $name $step | shows '$shown' | saves '$saved' | boxes ${ranges(CheckableSpan::class.java)} " +
            "icons ${ranges(CenteredImageSpan::class.java)} | lines ${editor.layout?.lineCount} height ${editor.layout?.height} cursor ${editor.selectionStart}")
        if (view == null || sdk != 35 || (step != "pasted" && step != "start")) return
        val bitmap = Bitmap.createBitmap(720, 420, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        editor.isCursorVisible = false
        view.draw(canvas)
        val bytes = java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val dir = File("build/probe").apply { mkdirs() }
        File(dir, "$name-$step.png").writeBytes(bytes)
        println("PROBEPNG $name-$step ${Base64.encodeToString(bytes, Base64.NO_WRAP)}")
    }
}
