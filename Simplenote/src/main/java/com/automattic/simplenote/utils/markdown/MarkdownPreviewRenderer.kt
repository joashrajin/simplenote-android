package com.automattic.simplenote.utils.markdown

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebView
import com.automattic.simplenote.NoteMarkdownFragment
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.ContextUtils
import com.automattic.simplenote.utils.ThemeUtils
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates asynchronous Markdown preview rendering, input deduplication,
 * job cancellation, and stale-result guards across phone and tablet previews.
 */
class MarkdownPreviewRenderer(
    private val formatContent: (css: String, text: String, fontSize: Int) -> String =
        NoteMarkdownFragment::getMarkdownFormattedContent,
) {
    private data class MarkdownRenderInput(
        val css: String,
        val text: String,
        val fontSize: Int,
    )

    private var renderJob: Job? = null
    private var lastRenderedInput: MarkdownRenderInput? = null
    private var inFlightInput: MarkdownRenderInput? = null

    val lastRenderedText: String?
        get() = lastRenderedInput?.text

    fun hasRendered(): Boolean = lastRenderedInput != null

    fun hasRenderedOrActiveJob(): Boolean = lastRenderedInput != null || renderJob?.isActive == true

    fun hasFontSizeChanged(fontSize: Int): Boolean =
        lastRenderedInput?.let { it.fontSize != fontSize } ?: false

    fun cancelInFlight() {
        renderJob?.cancel()
        renderJob = null
        inFlightInput = null
    }

    fun reset() {
        cancelInFlight()
        lastRenderedInput = null
    }

    fun render(
        scope: CoroutineScope,
        dispatcher: CoroutineDispatcher,
        webView: WebView,
        css: String,
        text: String,
        fontSize: Int = NoteMarkdownFragment.DEFAULT_FONT_SIZE_SP,
        isVisible: () -> Boolean,
        isCurrentWebView: (WebView) -> Boolean,
        onSkippedWhileHidden: () -> Unit = {},
        onBeforeLoad: () -> Unit = {},
    ) {
        render(
            scope = scope,
            dispatcher = dispatcher,
            css = css,
            text = text,
            fontSize = fontSize,
            isVisible = isVisible,
            isTargetValid = { isCurrentWebView(webView) },
            onSkippedWhileHidden = onSkippedWhileHidden,
            onHtmlReady = { html ->
                onBeforeLoad()
                webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            },
        )
    }

    internal fun render(
        scope: CoroutineScope,
        dispatcher: CoroutineDispatcher,
        css: String,
        text: String,
        fontSize: Int = NoteMarkdownFragment.DEFAULT_FONT_SIZE_SP,
        isVisible: () -> Boolean,
        isTargetValid: () -> Boolean,
        onSkippedWhileHidden: () -> Unit = {},
        onHtmlReady: (String) -> Unit,
    ) {
        if (!isVisible()) {
            cancelInFlight()
            onSkippedWhileHidden()
            return
        }

        val input = MarkdownRenderInput(css, text, fontSize)
        if (input == lastRenderedInput && renderJob?.isActive != true) {
            return
        }
        if (input == inFlightInput && renderJob?.isActive == true) {
            return
        }

        renderJob?.cancel()
        inFlightInput = input
        renderJob = scope.launch {
            val formattedContent = withContext(dispatcher) {
                formatContent(css, text, fontSize)
            }
            if (!isActive || inFlightInput != input) {
                return@launch
            }
            inFlightInput = null
            if (!isVisible() || !isTargetValid()) {
                onSkippedWhileHidden()
                return@launch
            }
            lastRenderedInput = input
            onHtmlReady(formattedContent)
        }
    }
}

fun loadMarkdownPreviewCss(context: Context): String? =
    ContextUtils.readCssFile(context, ThemeUtils.getCssFromStyle(context))

fun scheduleMarkdownScrollRestore(
    context: Context,
    preferences: SharedPreferences?,
    noteKeyProvider: () -> String?,
    shouldRestore: () -> Boolean = { true },
    onRestoreScroll: (Int) -> Unit,
) {
    if (!shouldRestore()) {
        return
    }
    val delay = context.resources.getInteger(android.R.integer.config_mediumAnimTime).toLong()
    Handler(Looper.getMainLooper()).postDelayed(
        {
            val key = noteKeyProvider() ?: return@postDelayed
            onRestoreScroll(preferences?.getInt(key, 0) ?: 0)
        },
        delay,
    )
}

fun WebView.configureMarkdownPreview(
    activity: Activity,
    preferences: SharedPreferences?,
    noteKeyProvider: () -> String?,
    shouldRestoreScroll: () -> Boolean = { true },
    onRestoreScroll: (Int) -> Unit,
    onPageLoaded: () -> Unit = {},
) {
    turnOffLocalAccess()
    syncTextZoom(activity.resources.configuration.fontScale)
    webViewClient = object : PreviewWebViewClient(activity) {
        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            if (shouldRestoreScroll()) {
                scheduleMarkdownScrollRestore(
                    context = activity,
                    preferences = preferences,
                    noteKeyProvider = noteKeyProvider,
                    onRestoreScroll = onRestoreScroll,
                )
                onPageLoaded()
            }
        }
    }
}

fun bindMissingWebViewButton(button: View) {
    button.setOnClickListener {
        BrowserUtils.launchBrowserOrShowError(button.context, BrowserUtils.URL_WEB_VIEW)
    }
}
