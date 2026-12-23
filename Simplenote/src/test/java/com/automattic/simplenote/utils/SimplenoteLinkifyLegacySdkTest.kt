package com.automattic.simplenote.utils

import android.app.Application
import android.text.SpannableStringBuilder
import android.text.style.URLSpan
import android.text.util.Linkify
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.concurrent.thread

/**
 * Before Android 9 the framework finds addresses through WebView, which the editor now asks for off the main thread.
 * Robolectric has no WebView provider, so only a device shows whether an address is linked there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [23, 26, 27])
class SimplenoteLinkifyLegacySdkTest {
    @Test
    fun offTheMainThreadFindsWhatTheMainThreadFound() {
        val text = "Mail a@example.com, call 555-123-4567, see www.example.com,\n" +
            "1600 Amphitheatre Parkway, Mountain View, CA 94043 and simplenote://note/abc"
        val onMain = TextView(ApplicationProvider.getApplicationContext())
        onMain.setText(SpannableStringBuilder(text), TextView.BufferType.EDITABLE)
        SimplenoteLinkify.addLinks(onMain, Linkify.ALL)
        val spanned = onMain.text as android.text.Spanned
        val expected = spanned.getSpans(0, spanned.length, URLSpan::class.java)
            .map { Triple(spanned.getSpanStart(it), spanned.getSpanEnd(it), it.url) }
            .sortedBy { it.first }

        var matches = emptyList<SimplenoteLinkify.LinkMatch>()
        var failure: Throwable? = null
        thread {
            runCatching { matches = SimplenoteLinkify.computeLinks(text, Linkify.ALL) }
                .onFailure { failure = it }
        }.join()

        assertEquals(null, failure)
        assertEquals(expected, matches.map { Triple(it.start, it.end, it.url) })
    }
}
