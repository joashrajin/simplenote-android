package com.automattic.simplenote.widgets

import android.graphics.RecordingCanvas
import android.graphics.RenderNode
import android.text.DynamicLayout
import android.widget.TextView

// The editor draws its text from blocks it records, which a test reads out of the platform's private fields.

/** How many lines are in blocks the next frame has to record again. */
internal fun linesToBeRecorded(editor: SimplenoteEditText): Int {
    val textEditor = requireNotNull(field(TextView::class.java, editor, "mEditor"))
    val layout = editor.layout as DynamicLayout
    val lastLines = blocks(layout, "getBlockEndLines") as IntArray
    val slots = blocks(layout, "getBlockIndices") as IntArray
    val recorded = field(textEditor.javaClass, textEditor, "mTextRenderNodes") as Array<*>
    return (0 until blocks(layout, "getNumberOfBlocks") as Int).sumOf { block ->
        val node = recorded.getOrNull(slots[block])
        if (node == null || field(node.javaClass, node, "isDirty") as Boolean) {
            lastLines[block] - if (block == 0) -1 else lastLines[block - 1]
        } else {
            0
        }
    }
}

/** Draws a frame and returns the first line of every recorded block that is not where the layout puts it. */
internal fun linesDrawnElsewhere(editor: SimplenoteEditText): List<Int> {
    val textEditor = requireNotNull(field(TextView::class.java, editor, "mEditor"))
    val layout = editor.layout as DynamicLayout
    val frame = RenderNode("frame")
    // Taller than the text, so that every block is drawn however the editor was last measured.
    frame.setPosition(0, 0, editor.width, layout.height * 2)
    val canvas: RecordingCanvas = frame.beginRecording()
    val draw = textEditor.javaClass.declaredMethods.single { it.name == "drawHardwareAccelerated" }
    draw.isAccessible = true
    // Before Android 14 it takes the highlight and the cursor offset only.
    if (draw.parameterTypes.size == 5) {
        draw.invoke(textEditor, canvas, layout, null, null, 0)
    } else {
        draw.invoke(textEditor, canvas, layout, null, null, null, editor.paint, 0, false)
    }
    frame.endRecording()

    val lastLines = blocks(layout, "getBlockEndLines") as IntArray
    val slots = blocks(layout, "getBlockIndices") as IntArray
    val recorded = field(textEditor.javaClass, textEditor, "mTextRenderNodes") as Array<*>
    return (0 until blocks(layout, "getNumberOfBlocks") as Int).mapNotNull { block ->
        val firstLine = if (block == 0) 0 else lastLines[block - 1] + 1
        val node = requireNotNull(recorded.getOrNull(slots[block])) { "Line $firstLine was never drawn" }
        val drawn = field(node.javaClass, node, "renderNode") as RenderNode
        firstLine.takeIf { drawn.top != layout.getLineTop(firstLine) }
    }
}

internal fun field(owner: Class<*>, target: Any, name: String): Any? =
    owner.getDeclaredField(name).apply { isAccessible = true }.get(target)

internal fun blocks(layout: DynamicLayout, getter: String): Any =
    requireNotNull(DynamicLayout::class.java.getDeclaredMethod(getter).apply { isAccessible = true }.invoke(layout))
