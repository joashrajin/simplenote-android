package com.automattic.simplenote.benchmark

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import com.automattic.simplenote.NoteEditorActivity
import com.automattic.simplenote.NoteEditorFragment
import com.automattic.simplenote.R
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.simperium.client.Bucket
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val SETTLE_MILLIS = 2000L
private const val WARMUP_KEYS = 40
private const val MEASURED_KEYS = 300
private val NOTE_SIZES = listOf(5_000, 50_000)

/**
 * Measures typing in the middle of a long note: wall time per keystroke (key dispatch plus everything the editor
 * does on the main thread before it goes idle) and the frame stats Android records while typing. Each size is run
 * with plain prose and with mixed content (checklists, bullets and links), because checklist spans are what make
 * typing slow. It is a measurement, not a check, so it only runs when asked for:
 *
 * ```
 * adb shell am instrument -w -e class com.automattic.simplenote.benchmark.EditorTypingBenchmark \
 *     -e editorBenchmark true com.automattic.simplenote.debug.test/com.automattic.simplenote.ScreenshotAppRunner
 * ```
 *
 * Results are reported as instrumentation status lines prefixed with `bench`. Compare builds on the same device,
 * the same build type, and after `adb shell cmd package compile -m speed -f <package>`.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class EditorTypingBenchmark {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val packageName = instrumentation.targetContext.packageName

    @Test
    fun typingInTheMiddleOfALongNote() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("editorBenchmark") == "true")
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        assumeTrue("Needs the production Simplenote application", app is Simplenote)
        val bucket = notesBucket(app)

        NOTE_SIZES.forEach { size -> listOf(false, true).forEach { mixed -> measure(bucket, size, mixed) } }
    }

    private fun notesBucket(app: android.app.Application): Bucket<Note> =
        EntryPointAccessors.fromApplication(app, AppEntryPoint::class.java).notesBucket()

    private fun measure(bucket: Bucket<Note>, size: Int, mixed: Boolean) {
        val note = bucket.newObject("typing-benchmark-$size-" + System.nanoTime())
        note.content = longNote(size, mixed)
        note.save()

        val scenario = ActivityScenario.launch<NoteEditorActivity>(
            Intent(instrumentation.targetContext, NoteEditorActivity::class.java)
                .putExtra(NoteEditorFragment.ARG_ITEM_ID, note.simperiumKey)
        )
        try {
            instrumentation.waitForIdleSync()
            SystemClock.sleep(SETTLE_MILLIS)
            instrumentation.runOnMainSync {
                val editor = editor()
                editor.requestFocus()
                editor.setSelection(editor.length() / 2)
                hideScrollBars(editor)
            }
            type(WARMUP_KEYS)
            SystemClock.sleep(SETTLE_MILLIS)

            device.executeShellCommand("dumpsys gfxinfo $packageName reset")
            val perKeyMillis = type(MEASURED_KEYS).sorted()
            val gfx = device.executeShellCommand("dumpsys gfxinfo $packageName")

            report(size, mixed, perKeyMillis, gfx)
        } finally {
            scenario.close()
            note.delete()
        }
    }

    private fun editor(): SimplenoteEditText {
        val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<NoteEditorActivity>()
            .single()
        val fragment = activity.supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()
        return fragment.requireView().findViewById(R.id.note_content)
    }

    /**
     * A fading scroll bar redraws every frame for about 250 ms, and `waitForIdleSync` cannot return until it stops,
     * so the whole fade would be charged to one keystroke. No frame is late while it fades.
     */
    private fun hideScrollBars(editor: View) {
        var view: View? = editor
        while (view != null) {
            view.isVerticalScrollBarEnabled = false
            view.isHorizontalScrollBarEnabled = false
            view = view.parent as? View
        }
    }

    private fun type(count: Int): List<Double> = List(count) { index ->
        val keyCode = if (index % 6 == 5) KeyEvent.KEYCODE_SPACE else KeyEvent.KEYCODE_A + index % 26
        val start = System.nanoTime()
        instrumentation.sendKeyDownUpSync(keyCode)
        instrumentation.waitForIdleSync()
        (System.nanoTime() - start) / 1_000_000.0
    }

    private fun report(size: Int, mixed: Boolean, sorted: List<Double>, gfx: String) {
        fun percentile(p: Int) = sorted[((sorted.size - 1) * p) / 100]
        fun gfxLine(label: String) =
            gfx.lineSequence().map { it.trim() }.firstOrNull { it.startsWith(label) } ?: "$label n/a"

        val lines = listOf(
            "chars=$size content=${if (mixed) "mixed" else "plain"} keys=${sorted.size}",
            "perKeyMs p50=%.1f p90=%.1f p99=%.1f max=%.1f mean=%.1f".format(
                percentile(50), percentile(90), percentile(99), sorted.last(), sorted.average()
            ),
            gfxLine("Total frames rendered:"),
            gfxLine("Janky frames:"),
            gfxLine("50th percentile:"),
            gfxLine("90th percentile:"),
            gfxLine("99th percentile:"),
        )
        val stream = lines.joinToString("") { "bench $it\n" }
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", stream) })
    }

    private fun longNote(size: Int, mixed: Boolean): String {
        val text = StringBuilder("Typing benchmark\n\n")
        var line = 0
        while (text.length < size) {
            text.append(
                when (if (mixed) line % 5 else 0) {
                    0 -> "Paragraph $line with ordinary prose about plans, errands and ideas worth keeping.\n"
                    1 -> "- Bullet point $line for the list\n"
                    2 -> "- [ ] Checklist item $line\n"
                    3 -> "See https://example.com/notes/$line for details.\n"
                    else -> "\n"
                }
            )
            line++
        }
        return text.substring(0, size)
    }
}
