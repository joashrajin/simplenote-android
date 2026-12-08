package com.automattic.simplenote.utils

import android.text.Spanned
import androidx.core.text.HtmlCompat as AndroidXHtmlCompat

object HtmlCompat {
    @JvmStatic
    fun fromHtml(source: String): Spanned {
        return AndroidXHtmlCompat.fromHtml(source, AndroidXHtmlCompat.FROM_HTML_MODE_LEGACY)
    }
}
