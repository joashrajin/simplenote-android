package com.automattic.simplenote.widgets

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteEditTextProcessChecklistsBenchmarkTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))

    @Test
    fun editingBracketParagraphDoesNotScaleWithTotalNoteLength() {
        val shortNote = noteOfLength(2_000)
        val longNote = noteOfLength(50_000)

        val shortEditText = SimplenoteEditText(context).apply { setText(shortNote) }
        val longEditText = SimplenoteEditText(context).apply { setText(longNote) }

        val shortEditOffset = shortNote.lastIndexOf("[link]")
        val longEditOffset = longNote.lastIndexOf("[link]")

        // Warm up JIT and regex paths.
        repeat(WARMUP_ITERATIONS) {
            shortEditText.processChecklists(shortEditOffset, 1)
            longEditText.processChecklists(longEditOffset, 1)
        }

        val shortMedianNs = medianBatchNanos {
            shortEditText.processChecklists(shortEditOffset, 1)
        }
        val longMedianNs = medianBatchNanos {
            longEditText.processChecklists(longEditOffset, 1)
        }

        val shortUsPerCall = shortMedianNs.toDouble() / BATCH_ITERATIONS / 1_000.0
        val longUsPerCall = longMedianNs.toDouble() / BATCH_ITERATIONS / 1_000.0
        val ratio = longMedianNs.toDouble() / shortMedianNs.coerceAtLeast(1L).toDouble()

        println(
            "processChecklists benchmark (2k vs 50k chars): " +
                "2k=%.2fus/call, 50k=%.2fus/call, ratio=%.2fx".format(shortUsPerCall, longUsPerCall, ratio)
        )

        assertTrue(
            (
                "Expected 50k-char note runtime (%.2fus/call) not to scale with total note length vs " +
                    "2k-char note (%.2fus/call); ratio=%.2fx"
                ).format(longUsPerCall, shortUsPerCall, ratio),
            ratio < MAX_ALLOWED_RATIO
        )
    }

    private fun medianBatchNanos(block: () -> Unit): Long {
        val samples = LongArray(MEASUREMENT_ROUNDS)
        for (round in 0 until MEASUREMENT_ROUNDS) {
            val startNs = System.nanoTime()
            repeat(BATCH_ITERATIONS) { block() }
            samples[round] = System.nanoTime() - startNs
        }
        samples.sort()
        return samples[samples.size / 2]
    }

    private fun noteOfLength(targetLength: Int): String {
        val editedParagraph = "See [link] for details"
        val fillerLine = "Lorem ipsum dolor sit amet, consectetur adipiscing elit.\n"
        val sb = StringBuilder(targetLength + fillerLine.length)
        while (sb.length + editedParagraph.length < targetLength) {
            sb.append(fillerLine)
        }
        sb.append(editedParagraph)
        return sb.toString()
    }

    companion object {
        private const val WARMUP_ITERATIONS = 50
        private const val BATCH_ITERATIONS = 100
        private const val MEASUREMENT_ROUNDS = 7
        private const val MAX_ALLOWED_RATIO = 5.0
    }
}
