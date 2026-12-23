package com.automattic.simplenote.utils.markdown

import android.app.Activity
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import java.io.ByteArrayInputStream
import java.util.Locale

object MarkdownPreviewWebViewHelper {
    private val ALLOWED_EXTERNAL_SCHEMES = setOf("http", "https", "mailto")

    fun configure(
        webView: WebView,
        activity: Activity,
        onPageFinished: () -> Unit
    ) {
        hardenSettings(webView)
        webView.webViewClient = createWebViewClient(activity, onPageFinished)
    }

    @Suppress("DEPRECATION")
    private fun hardenSettings(webView: WebView) {
        webView.settings.apply {
            javaScriptEnabled = false
            blockNetworkLoads = true
            loadsImagesAutomatically = false
            allowContentAccess = false
            allowFileAccess = false
            saveFormData = false
        }
    }

    private fun createWebViewClient(
        activity: Activity,
        onPageFinishedCallback: () -> Unit
    ): WebViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            onPageFinishedCallback()
        }

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse {
            return WebResourceResponse(
                "text/plain",
                "utf-8",
                403,
                "Forbidden",
                emptyMap(),
                ByteArrayInputStream(ByteArray(0))
            )
        }

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest
        ): Boolean {
            if (!request.hasGesture()) {
                return true
            }

            val uri = request.url ?: return true
            val url = uri.toString()

            if (url.startsWith(SIMPLENOTE_LINK_PREFIX)) {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.INTERNOTE_LINK_TAPPED,
                    AnalyticsTracker.CATEGORY_LINK,
                    "internote_link_tapped_markdown"
                )
                SimplenoteLinkify.openNote(activity, url.removePrefix(SIMPLENOTE_LINK_PREFIX))
            } else if (uri.scheme?.lowercase(Locale.US) in ALLOWED_EXTERNAL_SCHEMES) {
                BrowserUtils.launchBrowserOrShowError(activity, url)
            }

            return true
        }
    }
}
