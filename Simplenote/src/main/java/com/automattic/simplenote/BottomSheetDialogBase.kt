package com.automattic.simplenote

import com.automattic.simplenote.utils.SystemBarUtils
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * Base of the editor bottom sheets. The sheet dialog inherits the activity theme's Material 3
 * bottomSheetDialogTheme (surface, 28dp top corners, width clamp via the bottomSheetStyle's
 * android:maxWidth), so the base only keeps the system-bar treatment of the sheet window.
 */
open class BottomSheetDialogBase : BottomSheetDialogFragment() {
    override fun onStart() {
        super.onStart()

        dialog?.let { SystemBarUtils.applyToSheet(it) }
    }
}
