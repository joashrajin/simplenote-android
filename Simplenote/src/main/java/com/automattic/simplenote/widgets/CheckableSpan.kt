package com.automattic.simplenote.widgets

import android.view.View

class CheckableSpan {
    var isChecked = false

    fun onClick(view: View) {
        isChecked = !isChecked
        if (view is SimplenoteEditText) {
            try {
                view.toggleCheckbox(this)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}
