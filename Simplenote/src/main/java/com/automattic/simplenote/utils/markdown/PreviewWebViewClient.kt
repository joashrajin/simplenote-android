package com.automattic.simplenote.utils.markdown

import android.app.Activity
import android.content.ActivityNotFoundException
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import kotlin.math.roundToInt

/** Opens the links tapped in either Preview. */
open class PreviewWebViewClient(private val activity: Activity) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        // A page can also ask to navigate without a tap, for example with a meta refresh.
        if (request.hasGesture()) {
            openLink(request.url.normalizeScheme())
        }

        return true
    }

    private fun openLink(uri: Uri) {
        val url = uri.toString()

        if (url.startsWith(SIMPLENOTE_LINK_PREFIX)) {
            AnalyticsTracker.track(
                AnalyticsTracker.Stat.INTERNOTE_LINK_TAPPED,
                AnalyticsTracker.CATEGORY_LINK,
                "internote_link_tapped_markdown"
            )
            SimplenoteLinkify.openNote(activity, url.removePrefix(SIMPLENOTE_LINK_PREFIX))
        } else if (uri.scheme in UNSUPPORTED_SCHEMES) {
            BrowserUtils.showDialogErrorException(activity, url)
        } else {
            try {
                BrowserUtils.launchBrowserOrShowError(activity, url)
            } catch (_: ActivityNotFoundException) {
                BrowserUtils.showDialogErrorException(activity, url)
            } catch (_: SecurityException) {
                BrowserUtils.showDialogErrorException(activity, url)
            }
        }
    }

    private companion object {
        val UNSUPPORTED_SCHEMES = setOf("javascript", "file", "content", "data", "intent", "blob")
    }
}

/** A Preview shows only what is in the note and on the web. */
fun WebView.turnOffLocalAccess() {
    settings.allowFileAccess = false
    settings.allowContentAccess = false
}

private const val DEFAULT_TEXT_ZOOM = 100
internal const val MIN_TEXT_ZOOM = 50
internal const val MAX_TEXT_ZOOM = 300

internal fun calculateTextZoom(fontScale: Float): Int {
    if (!fontScale.isFinite()) {
        return DEFAULT_TEXT_ZOOM
    }
    return (fontScale * 100f).roundToInt().coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
}

/** Syncs WebView text zoom with Android system font scaling. */
fun WebView.syncTextZoom(fontScale: Float) {
    settings.textZoom = calculateTextZoom(fontScale)
}
