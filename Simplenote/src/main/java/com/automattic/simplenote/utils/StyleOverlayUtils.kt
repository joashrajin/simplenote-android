package com.automattic.simplenote.utils

import android.content.Context
import androidx.annotation.StyleRes
import com.automattic.simplenote.R

object StyleOverlayUtils {
    @JvmStatic
    @StyleRes
    fun getStyleOverlay(context: Context): Int {
        return getStyleOverlay(PrefUtils.getStyleIndexSelected(context))
    }

    @JvmStatic
    @StyleRes
    fun getStyleOverlay(styleIndex: Int): Int {
        return when (styleIndex) {
            ThemeUtils.STYLE_BLACK -> R.style.ThemeOverlay_Simplestyle_Style_Black
            ThemeUtils.STYLE_CLASSIC -> R.style.ThemeOverlay_Simplestyle_Style_Classic
            ThemeUtils.STYLE_MATRIX -> R.style.ThemeOverlay_Simplestyle_Style_Matrix
            ThemeUtils.STYLE_MONO -> R.style.ThemeOverlay_Simplestyle_Style_Mono
            ThemeUtils.STYLE_PUBLICATION -> R.style.ThemeOverlay_Simplestyle_Style_Publication
            ThemeUtils.STYLE_SEPIA -> R.style.ThemeOverlay_Simplestyle_Style_Sepia
            else -> R.style.ThemeOverlay_Simplestyle_Style_Default
        }
    }
}
