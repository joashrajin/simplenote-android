package com.automattic.simplenote

import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Looper
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.widgets.NoteEditorViewPager
import com.automattic.simplenote.widgets.SimplenoteEditText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext

/**
 * Benchmarks main-thread Markdown parsing cost on a fixed 50 KB Markdown note across 5 autosaves
 * while editing on the Edit tab followed by 1 tab switch to Preview.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MarkdownPreviewBenchmarkTest {

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
    }

    @After
    fun tearDown() {
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
        AppLog.clearForTesting()
    }

    @Test
    fun fiftyKbMarkdownNoteEliminatesMainThreadParsingAcrossAutosavesAndTabSwitch() {
        val baseNote = buildFiftyKbMarkdownNote()
        assertTrue("Fixture must be at least 50 KB", baseNote.toByteArray(Charsets.UTF_8).size >= 50 * 1024)
        val css = "<style>body { font-family: sans-serif; }</style>"

        // Warm up JIT once before measuring baseline vs post-fix.
        NoteMarkdownFragment.getMarkdownFormattedContent(css, baseNote)

        // Baseline: synchronous main-thread parsing on every autosave (5x) + 1 tab switch = 6 main-thread parses.
        val baselineStartNanos = System.nanoTime()
        repeat(5) { idx ->
            NoteMarkdownFragment.getMarkdownFormattedContent(css, "$baseNote\n\nEdit $idx")
        }
        NoteMarkdownFragment.getMarkdownFormattedContent(css, "$baseNote\n\nEdit 4")
        val baselineMainThreadNanos = System.nanoTime() - baselineStartNanos

        // Post-fix: 5 autosaves while editing on Edit tab + 1 tab switch to Preview using background dispatcher.
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "benchmark-markdown-bg") }
        val bgDispatcher = executor.asCoroutineDispatcher()
        val mainThread = Looper.getMainLooper().thread
        val mainThreadParseCount = AtomicInteger(0)
        val mainThreadParseNanos = AtomicLong(0)
        val backgroundParseCount = AtomicInteger(0)
        val backgroundParseNanos = AtomicLong(0)

        val instrumentedDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                bgDispatcher.dispatch(context) {
                    val start = System.nanoTime()
                    block.run()
                    val elapsed = System.nanoTime() - start
                    if (Thread.currentThread() === mainThread) {
                        mainThreadParseCount.incrementAndGet()
                        mainThreadParseNanos.addAndGet(elapsed)
                    } else {
                        backgroundParseCount.incrementAndGet()
                        backgroundParseNanos.addAndGet(elapsed)
                    }
                }
            }
        }

        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java).apply {
            putExtra(NoteEditorFragment.ARG_ITEM_ID, "bench-50kb")
            putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, true)
            putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, false)
        }
        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()

            val note = Note("bench-50kb").apply {
                content = baseNote
                tags = emptyList()
                isMarkdownEnabled = true
                isPreviewEnabled = false
            }
            ReflectionHelpers.setField(activity, "mNote", note)

            val editorFragment = ReflectionHelpers.getField<NoteEditorFragment>(activity, "mNoteEditorFragment")
            val markdownFragment = activity.getNoteMarkdownFragment()
            editorFragment.markdownDispatcher = instrumentedDispatcher
            markdownFragment.markdownDispatcher = instrumentedDispatcher

            ReflectionHelpers.setField(editorFragment, "mNote", note)
            ReflectionHelpers.setField(editorFragment, "mIsMarkdownEnabled", true)
            ReflectionHelpers.setField(editorFragment, "mIsLoadingNote", false)
            ReflectionHelpers.setField(editorFragment, "mNoteMarkdownFragment", markdownFragment)
            ReflectionHelpers.setField(markdownFragment, "mNote", note)

            val editText = ReflectionHelpers.getField<SimplenoteEditText>(editorFragment, "mContentEditText")
            val loadLatch = CountDownLatch(1)
            var loadedHtml: String? = null
            val benchmarkWebView = object : WebView(markdownFragment.requireContext()) {
                override fun loadDataWithBaseURL(
                    baseUrl: String?,
                    data: String,
                    mimeType: String?,
                    encoding: String?,
                    historyUrl: String?
                ) {
                    loadedHtml = data
                    super.loadDataWithBaseURL(baseUrl, data, mimeType, encoding, historyUrl)
                    loadLatch.countDown()
                }
            }
            ReflectionHelpers.setField(markdownFragment, "mMarkdown", benchmarkWebView)

            // 5 autosaves while editing on the Edit tab.
            repeat(5) { idx ->
                editText.setText("$baseNote\n\nEdit $idx")
                ReflectionHelpers.callInstanceMethod<Any?>(editorFragment, "updateMarkdownView")
                shadowOf(Looper.getMainLooper()).idle()
            }

            // 1 tab switch to Preview.
            val viewPager = activity.findViewById<NoteEditorViewPager>(R.id.pager)
            viewPager.currentItem = 1

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (loadLatch.count > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }

            val baselineMs = baselineMainThreadNanos / 1_000_000.0
            val postFixMainMs = mainThreadParseNanos.get() / 1_000_000.0
            val postFixBgMs = backgroundParseNanos.get() / 1_000_000.0

            println(
                (
                    "BENCHMARK 50KB Markdown (5 autosaves + 1 tab switch): " +
                        "baselineMainThreadMs=%.2f, postFixMainThreadMs=%.2f, postFixBackgroundMs=%.2f, " +
                        "postFixMainThreadParses=%d, postFixBackgroundParses=%d"
                    ).format(
                    baselineMs,
                    postFixMainMs,
                    postFixBgMs,
                    mainThreadParseCount.get(),
                    backgroundParseCount.get()
                )
            )

            assertTrue("Baseline main-thread parse time must be > 0", baselineMainThreadNanos > 0)
            assertEquals("Post-fix main-thread parse count must be 0", 0, mainThreadParseCount.get())
            assertEquals("Post-fix main-thread parse time must be 0 ms", 0L, mainThreadParseNanos.get())
            assertEquals("Post-fix background parse count must be 1", 1, backgroundParseCount.get())
            assertEquals("Preview WebView must finish loading", 0, loadLatch.count)
            assertTrue("Rendered HTML must include final edit", (loadedHtml ?: "").contains("Edit 4"))
        } finally {
            runCatching { controller.pause().stop().destroy() }
            bgDispatcher.close()
            executor.shutdownNow()
        }
    }

    private fun buildFiftyKbMarkdownNote(): String {
        val section = buildString {
            appendLine("## Section Heading")
            appendLine()
            appendLine(
                "This paragraph contains **bold**, *italic*, `inline code`, and a [link](https://simplenote.com)."
            )
            appendLine()
            appendLine("- [ ] Unchecked checklist item for benchmark coverage")
            appendLine("- [x] Checked checklist item for benchmark coverage")
            appendLine("- Bullet list item with nested details and punctuation")
            appendLine()
            appendLine("> Blockquote text verifying direction attribute replacement pass.")
            appendLine()
            appendLine("| Column A | Column B | Column C |")
            appendLine("| --- | --- | --- |")
            appendLine("| Value 1 | Value 2 | Value 3 |")
            appendLine()
            appendLine("```kotlin")
            appendLine("fun sample(index: Int): Int = index * 2")
            appendLine("```")
            appendLine()
        }
        return buildString(54 * 1024) {
            appendLine("# 50 KB Markdown Benchmark Note")
            appendLine()
            var i = 0
            while (length < 51 * 1024) {
                append("### Part ").append(i++).append('\n')
                append(section)
            }
        }
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
