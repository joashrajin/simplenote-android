package com.automattic.simplenote

import android.app.Dialog
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.SystemBarUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * Base of the editor bottom sheets. The sheet dialog inherits the activity theme's Material 3
 * bottomSheetDialogTheme (surface, 28dp top corners, width clamp via the bottomSheetStyle's
 * android:maxWidth), so the base only keeps the system-bar treatment, the navigation bar inset and the passcode flag
 * of the sheet window.
 */
open class BottomSheetDialogBase : BottomSheetDialogFragment() {
    override fun onStart() {
        super.onStart()

        dialog?.let {
            SystemBarUtils.applyToSheet(it)
            endAboveNavigationBar(it)
        }
        followPasscodeLock()
    }

    // The lock can be turned on or off while another screen covers an open sheet.
    override fun onResume() {
        super.onResume()
        followPasscodeLock()
    }

    // From API 35 the sheet window is edge to edge, so the sheet would run under the navigation bar. Ending the sheet
    // area above the bar, and consuming that inset, keeps every visible row clear. It must be in place before the
    // sheet is first laid out: the padding Material gives the sheet itself can come too late to move it.
    private fun endAboveNavigationBar(sheetDialog: Dialog) {
        val container = sheetDialog.findViewById<View>(com.google.android.material.R.id.container) ?: return
        ViewCompat.setOnApplyWindowInsetsListener(container) { view, windowInsets ->
            // Before API 35 applyToSheet paints the bar and Material fits the sheet window to the bars.
            if (view.fitsSystemWindows) {
                return@setOnApplyWindowInsetsListener ViewCompat.onApplyWindowInsets(view, windowInsets)
            }
            val navigationBar = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, navigationBar)
            windowInsets.inset(0, 0, 0, navigationBar)
        }
        // Paint the strip under the bar in the sheet colour, as applyToSheet paints the bar before API 35.
        val surface = ThemeUtils.getColorFromAttribute(sheetDialog.context, R.attr.colorSurfaceContainerLow)
        container.background = object : ColorDrawable(surface) {
            override fun draw(canvas: Canvas) {
                val save = canvas.save()
                canvas.clipRect(bounds.left, bounds.bottom - container.paddingBottom, bounds.right, bounds.bottom)
                super.draw(canvas)
                canvas.restoreToCount(save)
            }
        }
        ViewCompat.requestApplyInsets(container)
    }

    private fun followPasscodeLock() {
        dialog?.window?.let { DisplayUtils.disableScreenshotsIfLocked(it) }
    }
}
