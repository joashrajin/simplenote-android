package com.automattic.simplenote.utils.markdown

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class MarkdownPreviewRendererTest {

    @Test
    fun identicalInputAfterCompletedRenderIsDeduplicated() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var formatCalls = 0
        val loadedHtml = mutableListOf<String>()
        val renderer = MarkdownPreviewRenderer { css, text, fontSize ->
            formatCalls++
            "$css:$text:$fontSize"
        }

        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Hello",
            fontSize = 16,
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()

        assertEquals(1, formatCalls)
        assertEquals(listOf("<style/>:# Hello:16"), loadedHtml)
        assertTrue(renderer.hasRenderedOrActiveJob())
        assertEquals("# Hello", renderer.lastRenderedText)
        assertFalse(renderer.hasFontSizeChanged(16))
        assertTrue(renderer.hasFontSizeChanged(20))

        // Same (css, text, fontSize) does not re-parse or reload.
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Hello",
            fontSize = 16,
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()

        assertEquals(1, formatCalls)
        assertEquals(1, loadedHtml.size)

        // Different CSS triggers a re-render even with identical text and fontSize.
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style>dark</style>",
            text = "# Hello",
            fontSize = 16,
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()

        assertEquals(2, formatCalls)
        assertEquals(listOf("<style/>:# Hello:16", "<style>dark</style>:# Hello:16"), loadedHtml)

        // Different fontSize triggers a re-render even with identical CSS and text.
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style>dark</style>",
            text = "# Hello",
            fontSize = 20,
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()

        assertEquals(3, formatCalls)
        assertEquals(
            listOf("<style/>:# Hello:16", "<style>dark</style>:# Hello:16", "<style>dark</style>:# Hello:20"),
            loadedHtml,
        )
        assertFalse(renderer.hasFontSizeChanged(20))
    }

    @Test
    fun identicalInFlightInputIsDeduplicatedWithoutCanceling() = runTest {
        // Run by hand, so a formatted result can be held back before the renderer receives it.
        val dispatcher = HeldDispatcher()
        var formatCalls = 0
        val loadedHtml = mutableListOf<String>()
        val renderer = MarkdownPreviewRenderer { css, text, _ ->
            formatCalls++
            "$css:$text"
        }

        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Same",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()
        dispatcher.runHeld()
        assertTrue(renderer.hasRenderedOrActiveJob())

        // Re-requesting the same in-flight input is a no-op.
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Same",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()
        dispatcher.runHeld()
        runCurrent()

        assertEquals(1, formatCalls)
        assertEquals(listOf("<style/>:# Same"), loadedHtml)
    }

    @Test
    fun rapidUpdatesCancelEarlierJobsAndDeliverOnlyFinalHtml() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val loadedHtml = mutableListOf<String>()
        val renderer = MarkdownPreviewRenderer { css, text, _ -> "$css:$text" }

        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# First",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Second",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Final",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()

        assertEquals(listOf("<style/>:# Final"), loadedHtml)
    }

    @Test
    fun cancelInFlightCancelsActiveJobWhilePreservingLastRenderedInput() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var formatCalls = 0
        val loadedHtml = mutableListOf<String>()
        val renderer = MarkdownPreviewRenderer { css, text, _ ->
            formatCalls++
            "$css:$text"
        }

        // Complete an initial render.
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Initial",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()
        assertEquals(1, formatCalls)

        // Start a second render and cancel it in-flight.
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Pending",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        renderer.cancelInFlight()
        runCurrent()

        assertEquals(listOf("<style/>:# Initial"), loadedHtml)
        assertTrue(renderer.hasRenderedOrActiveJob())

        // Requesting the previously completed input is still deduplicated.
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Initial",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()

        assertEquals(1, formatCalls)
        assertEquals(listOf("<style/>:# Initial"), loadedHtml)
    }

    @Test
    fun resetCancelsInFlightAndClearsCachedInput() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var formatCalls = 0
        val loadedHtml = mutableListOf<String>()
        val renderer = MarkdownPreviewRenderer { css, text, _ ->
            formatCalls++
            "$css:$text"
        }

        assertFalse(renderer.hasRenderedOrActiveJob())

        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Cached",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()
        assertTrue(renderer.hasRenderedOrActiveJob())
        assertEquals(1, formatCalls)

        renderer.reset()
        assertFalse(renderer.hasRenderedOrActiveJob())

        // Identical input re-renders after reset.
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Cached",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()

        assertEquals(2, formatCalls)
        assertEquals(listOf("<style/>:# Cached", "<style/>:# Cached"), loadedHtml)
    }

    @Test
    fun hiddenBeforeRenderCancelsInFlightAndInvokesSkippedCallback() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var skippedCount = 0
        val loadedHtml = mutableListOf<String>()
        val renderer = MarkdownPreviewRenderer { css, text, _ -> "$css:$text" }

        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# First",
            isVisible = { true },
            isTargetValid = { true },
            onHtmlReady = { loadedHtml.add(it) },
        )
        assertTrue(renderer.hasRenderedOrActiveJob())

        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# Hidden",
            isVisible = { false },
            isTargetValid = { true },
            onSkippedWhileHidden = { skippedCount++ },
            onHtmlReady = { loadedHtml.add(it) },
        )
        runCurrent()

        assertFalse(renderer.hasRenderedOrActiveJob())
        assertEquals(1, skippedCount)
        assertTrue(loadedHtml.isEmpty())
    }

    @Test
    fun becomingHiddenOrInvalidTargetMidParseRejectsStaleResult() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var visible = true
        var targetValid = true
        var skippedCount = 0
        val loadedHtml = mutableListOf<String>()
        val renderer = MarkdownPreviewRenderer { css, text, _ -> "$css:$text" }

        // Hidden mid-parse.
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# MidHide",
            isVisible = { visible },
            isTargetValid = { targetValid },
            onSkippedWhileHidden = { skippedCount++ },
            onHtmlReady = { loadedHtml.add(it) },
        )
        visible = false
        runCurrent()

        assertEquals(1, skippedCount)
        assertTrue(loadedHtml.isEmpty())
        assertFalse(renderer.hasRenderedOrActiveJob())

        // Target invalidated mid-parse (e.g., WebView swapped or destroyed).
        visible = true
        renderer.render(
            scope = this,
            dispatcher = dispatcher,
            css = "<style/>",
            text = "# StaleTarget",
            isVisible = { visible },
            isTargetValid = { targetValid },
            onSkippedWhileHidden = { skippedCount++ },
            onHtmlReady = { loadedHtml.add(it) },
        )
        targetValid = false
        runCurrent()

        assertEquals(2, skippedCount)
        assertTrue(loadedHtml.isEmpty())
        assertFalse(renderer.hasRenderedOrActiveJob())
    }

    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            held.add(block)
        }

        fun runHeld() {
            while (held.isNotEmpty()) held.removeFirst().run()
        }
    }
}
