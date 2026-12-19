package com.automattic.simplenote.utils

import android.app.Application
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.text.util.Linkify
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.widgets.CheckableSpan
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteLinkifyAsyncDiffTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun computeLinksAndApplyDiffMatchesAddLinksOnApi35() {
        assertParityWithAddLinks()
    }

    @Test
    @Config(application = Application::class, sdk = [23])
    fun computeLinksAndApplyDiffMatchesAddLinksOnApi23() {
        assertParityWithAddLinks()
    }

    @Test
    @Config(application = Application::class, sdk = [23])
    fun computeLinksRunsOffMainThreadOnApi23WithMapAddresses() {
        val text = "Visit https://simplenote.com or 1600 Amphitheatre Parkway, Mountain View, CA 94043 " +
            "or email test@example.com or simplenote://note/abc-123"
        val executor = Executors.newSingleThreadExecutor()
        try {
            val matches = executor.submit<List<SimplenoteLinkify.LinkMatch>> {
                SimplenoteLinkify.computeLinks(text, Linkify.ALL)
            }.get(10, TimeUnit.SECONDS)

            val urls = matches.map { it.url }.toSet()
            assertTrue(urls.contains("https://simplenote.com"))
            assertTrue(urls.contains("mailto:test@example.com"))
            assertTrue(urls.contains("simplenote://note/abc-123"))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun computeLinksReturnsEmptyForZeroMaskOrEmptyText() {
        assertTrue(SimplenoteLinkify.computeLinks("https://example.com", 0).isEmpty())
        assertTrue(SimplenoteLinkify.computeLinks("", Linkify.ALL).isEmpty())
    }

    @Test
    fun computeLinksReturnsSortedMatches() {
        val text = "first simplenote://note/a1 then https://example.com and user@example.org"

        val matches = SimplenoteLinkify.computeLinks(text, Linkify.ALL)

        assertEquals(3, matches.size)
        assertTrue(matches[0].start < matches[1].start)
        assertTrue(matches[1].start < matches[2].start)
        assertEquals("simplenote://note/a1", matches[0].url)
        assertEquals("https://example.com", matches[1].url)
        assertEquals("mailto:user@example.org", matches[2].url)
    }

    @Test
    fun applyLinkDiffPreservesUntouchedUrlSpansAndNonLinkSpans() {
        val editable = SpannableStringBuilder(
            "Title\n\u00A0 keep https://keep.example remove https://old.example add https://new.example"
        )
        val titleSize = RelativeSizeSpan(1.3f)
        val titleStyle = StyleSpan(Typeface.BOLD)
        val checkableSpan = CheckableSpan()
        val imageSpan = ImageSpan(ColorDrawable(0))
        editable.setSpan(titleSize, 0, 5, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
        editable.setSpan(titleStyle, 0, 5, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
        editable.setSpan(checkableSpan, 6, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(imageSpan, 6, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        val keepStart = editable.indexOf("https://keep.example")
        val keepEnd = keepStart + "https://keep.example".length
        val oldStart = editable.indexOf("https://old.example")
        val oldEnd = oldStart + "https://old.example".length
        val newStart = editable.indexOf("https://new.example")
        val newEnd = newStart + "https://new.example".length

        val keepSpan = URLSpan("https://keep.example")
        val oldSpan = URLSpan("https://old.example")
        editable.setSpan(keepSpan, keepStart, keepEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        editable.setSpan(oldSpan, oldStart, oldEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        val desired = listOf(
            SimplenoteLinkify.LinkMatch(keepStart, keepEnd, "https://keep.example"),
            SimplenoteLinkify.LinkMatch(newStart, newEnd, "https://new.example"),
        )

        val changed = SimplenoteLinkify.applyLinkDiff(editable, desired)

        assertTrue(changed)
        val urlSpans = editable.getSpans(0, editable.length, URLSpan::class.java)
            .sortedBy { editable.getSpanStart(it) }
        assertEquals(2, urlSpans.size)
        assertSame(keepSpan, urlSpans[0])
        assertEquals("https://new.example", urlSpans[1].url)
        assertEquals(newStart, editable.getSpanStart(urlSpans[1]))
        assertEquals(newEnd, editable.getSpanEnd(urlSpans[1]))

        // Non-link spans remain untouched
        assertSame(titleSize, editable.getSpans(0, editable.length, RelativeSizeSpan::class.java).single())
        assertSame(titleStyle, editable.getSpans(0, editable.length, StyleSpan::class.java).single())
        assertSame(checkableSpan, editable.getSpans(0, editable.length, CheckableSpan::class.java).single())
        assertSame(imageSpan, editable.getSpans(0, editable.length, ImageSpan::class.java).single())

        // Second identical diff is a no-op
        assertFalse(SimplenoteLinkify.applyLinkDiff(editable, desired))
    }

    @Test
    fun applyLinkDiffDoesNotTriggerTextWatcherOrResetSelection() {
        val editText = EditText(context)
        editText.setText("Check https://example.com and more text")
        editText.setSelection(12)
        var watcherCallbacks = 0
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                watcherCallbacks++
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                watcherCallbacks++
            }

            override fun afterTextChanged(s: Editable?) {
                watcherCallbacks++
            }
        })

        val matches = SimplenoteLinkify.computeLinks(editText.text.toString(), Linkify.ALL)
        val changed = SimplenoteLinkify.applyLinkDiff(editText.text, matches)

        assertTrue(changed)
        assertEquals(0, watcherCallbacks)
        assertEquals(12, editText.selectionStart)
        assertEquals(12, editText.selectionEnd)
    }

    @Test
    fun applyLinkDiffIgnoresOutOfBoundsMatchesWithoutThrowing() {
        val editable = SpannableStringBuilder("short")
        val matches = listOf(
            SimplenoteLinkify.LinkMatch(-1, 3, "https://bad-start.example"),
            SimplenoteLinkify.LinkMatch(0, 100, "https://bad-end.example"),
            SimplenoteLinkify.LinkMatch(3, 3, "https://empty.example"),
        )

        assertFalse(SimplenoteLinkify.applyLinkDiff(editable, matches))
        assertTrue(editable.getSpans(0, editable.length, URLSpan::class.java).isEmpty())
    }

    @Test
    fun benchmarkMainThreadLatencyOn50kCharNoteWith200Links() {
        val noteText = buildLargeNoteWithLinks(targetLength = 50_000, linkCount = 200)
        assertTrue(noteText.length >= 50_000)

        // Warm up regexes / Linkify internals before timing
        SimplenoteLinkify.computeLinks(noteText.substring(0, 2000), Linkify.ALL)

        val iterations = 5

        // BEFORE: synchronous SimplenoteLinkify.addLinks on Main for load, unchanged autosave, single-char edit
        val syncEditText = EditText(context)
        var syncLoadNanos = 0L
        var syncUnchangedNanos = 0L
        var syncSingleEditNanos = 0L
        repeat(iterations) {
            syncEditText.setText(noteText)
            val t0 = System.nanoTime()
            SimplenoteLinkify.addLinks(syncEditText, Linkify.ALL)
            syncLoadNanos += System.nanoTime() - t0

            val t1 = System.nanoTime()
            SimplenoteLinkify.addLinks(syncEditText, Linkify.ALL)
            syncUnchangedNanos += System.nanoTime() - t1

            syncEditText.text.insert(0, "a")
            val t2 = System.nanoTime()
            SimplenoteLinkify.addLinks(syncEditText, Linkify.ALL)
            syncSingleEditNanos += System.nanoTime() - t2
        }

        // AFTER: Main-thread work only (snapshot + applyLinkDiff; computeLinks runs off Main)
        val asyncEditText = EditText(context)
        var asyncLoadMainNanos = 0L
        var asyncUnchangedMainNanos = 0L
        var asyncSingleEditMainNanos = 0L
        repeat(iterations) {
            asyncEditText.setText(noteText)
            var dirty = true

            // Note load: snapshot on Main, compute off Main, diff on Main
            val t0Start = System.nanoTime()
            val loadSnapshot = if (dirty) {
                dirty = false
                asyncEditText.text.toString()
            } else {
                null
            }
            val t0Snap = System.nanoTime() - t0Start
            val loadMatches = SimplenoteLinkify.computeLinks(loadSnapshot!!, Linkify.ALL) // off Main
            val t0ApplyStart = System.nanoTime()
            SimplenoteLinkify.applyLinkDiff(asyncEditText.text, loadMatches)
            asyncLoadMainNanos += t0Snap + (System.nanoTime() - t0ApplyStart)

            // Unchanged autosave: dirty is false -> immediate return on Main
            val t1Start = System.nanoTime()
            if (dirty) {
                SimplenoteLinkify.computeLinks(asyncEditText.text.toString(), Linkify.ALL)
            }
            asyncUnchangedMainNanos += System.nanoTime() - t1Start

            // Single-character edit autosave: snapshot on Main, compute off Main, minimal diff on Main
            asyncEditText.text.insert(0, "a")
            dirty = true
            val t2Start = System.nanoTime()
            val editSnapshot = if (dirty) {
                dirty = false
                asyncEditText.text.toString()
            } else {
                null
            }
            val t2Snap = System.nanoTime() - t2Start
            val editMatches = SimplenoteLinkify.computeLinks(editSnapshot!!, Linkify.ALL) // off Main
            val t2ApplyStart = System.nanoTime()
            val diffChanged = SimplenoteLinkify.applyLinkDiff(asyncEditText.text, editMatches)
            asyncSingleEditMainNanos += t2Snap + (System.nanoTime() - t2ApplyStart)
            // Existing spans shifted with Editable.insert(0, "a"), so no URLSpan churn needed
            assertFalse(diffChanged)
        }

        val syncLoadMs = syncLoadNanos / 1_000_000.0 / iterations
        val asyncLoadMs = asyncLoadMainNanos / 1_000_000.0 / iterations
        val syncUnchangedMs = syncUnchangedNanos / 1_000_000.0 / iterations
        val asyncUnchangedMs = asyncUnchangedMainNanos / 1_000_000.0 / iterations
        val syncEditMs = syncSingleEditNanos / 1_000_000.0 / iterations
        val asyncEditMs = asyncSingleEditMainNanos / 1_000_000.0 / iterations

        println(
            "BENCHMARK (50k chars, 200 links, avg of $iterations runs): " +
                "load sync=${"%.2f".format(syncLoadMs)}ms vs asyncMain=${"%.2f".format(asyncLoadMs)}ms | " +
                "unchanged sync=${"%.2f".format(syncUnchangedMs)}ms vs asyncMain=${"%.4f".format(asyncUnchangedMs)}ms | " +
                "singleEdit sync=${"%.2f".format(syncEditMs)}ms vs asyncMain=${"%.2f".format(asyncEditMs)}ms"
        )

        assertTrue(
            "Expected async main-thread load time ($asyncLoadMs ms) < sync ($syncLoadMs ms)",
            asyncLoadMainNanos < syncLoadNanos
        )
        assertTrue(
            "Expected async main-thread unchanged autosave time ($asyncUnchangedMs ms) < sync ($syncUnchangedMs ms)",
            asyncUnchangedMainNanos < syncUnchangedNanos
        )
        assertTrue(
            "Expected async main-thread single-edit time ($asyncEditMs ms) < sync ($syncEditMs ms)",
            asyncSingleEditMainNanos < syncSingleEditNanos
        )
    }

    private fun assertParityWithAddLinks() {
        val sample = buildString {
            appendLine("Web: https://simplenote.com/help?a=1&b=2 and http://example.org/path")
            appendLine("Email: support@simplenote.com")
            appendLine("Phone: +1 (415) 555-0199")
            appendLine("Internote: simplenote://note/abc_123-def.456")
            appendLine("Markdown: [Title](simplenote://note/note-key-99)")
        }

        val baselineView = TextView(context)
        baselineView.setText(SpannableString(sample), TextView.BufferType.SPANNABLE)
        SimplenoteLinkify.addLinks(baselineView, Linkify.ALL)
        val baselineSpannable = baselineView.text as Spannable
        val baselineMatches = baselineSpannable.getSpans(0, baselineSpannable.length, URLSpan::class.java)
            .map {
                SimplenoteLinkify.LinkMatch(
                    baselineSpannable.getSpanStart(it),
                    baselineSpannable.getSpanEnd(it),
                    it.url
                )
            }
            .sortedWith(compareBy({ it.start }, { it.end }, { it.url }))

        val computed = SimplenoteLinkify.computeLinks(sample, Linkify.ALL)
        assertEquals(baselineMatches, computed)

        val editable = SpannableStringBuilder(sample)
        SimplenoteLinkify.applyLinkDiff(editable, computed)
        val appliedMatches = editable.getSpans(0, editable.length, URLSpan::class.java)
            .map {
                SimplenoteLinkify.LinkMatch(
                    editable.getSpanStart(it),
                    editable.getSpanEnd(it),
                    it.url
                )
            }
            .sortedWith(compareBy({ it.start }, { it.end }, { it.url }))

        assertEquals(baselineMatches, appliedMatches)
        assertTrue(appliedMatches.any { it.url == "https://simplenote.com/help?a=1&b=2" })
        assertTrue(appliedMatches.any { it.url == "mailto:support@simplenote.com" })
        assertTrue(appliedMatches.any { it.url.startsWith("tel:") })
        assertTrue(appliedMatches.any { it.url == "simplenote://note/abc_123-def.456" })
        assertTrue(appliedMatches.any { it.url == "simplenote://note/note-key-99" })
    }

    private fun buildLargeNoteWithLinks(targetLength: Int, linkCount: Int): String {
        val filler = "Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt. "
        val sb = StringBuilder(targetLength + 1024)
        for (i in 0 until linkCount) {
            sb.append("Item ").append(i).append(": ")
            when (i % 4) {
                0 -> sb.append("https://example.com/note/").append(i)
                1 -> sb.append("user").append(i).append("@example.org")
                2 -> sb.append("simplenote://note/key-").append(i)
                else -> sb.append("https://simplenote.com/docs/").append(i)
            }
            sb.append(' ').append(filler).append(filler).append('\n')
        }
        while (sb.length < targetLength) {
            sb.append(filler)
        }
        return sb.toString()
    }
}
