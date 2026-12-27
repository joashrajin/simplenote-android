package com.automattic.simplenote.utils

import android.content.Context
import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.text.HtmlCompat
import com.automattic.simplenote.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

object DialogUtils {
    /**
     * Show an alert dialog with a link to the support@simplenote.com email address,
     * which can be tapped to launch the device's email app.
     *
     * @param context   [Context] from which to determine theme and resources.
     * @param message   [String] for the dialog message.
     */
    @JvmStatic
    fun showDialogWithEmail(context: Context, message: String) {
        showDialogWithEmail(context, message, onRetry = null, onCancel = null)
    }

    /**
     * Show an alert dialog with a link to the support@simplenote.com email address and optional
     * Retry/Cancel actions.
     */
    @JvmStatic
    fun showDialogWithEmail(
        context: Context,
        message: String,
        onRetry: (() -> Unit)?,
        onCancel: (() -> Unit)? = null,
    ): AlertDialog {
        val accentHex = String.format(
            Locale.US,
            "%06x",
            ThemeUtils.getColorFromAttribute(context, R.attr.colorAccent) and 0xffffff
        )
        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.error)
            .setMessage(
                HtmlCompat.fromHtml(
                    String.format(
                        message,
                        context.getString(R.string.support_email),
                        "<span style=\"color:#",
                        accentHex,
                        "\">",
                        "</span>"
                    ),
                    HtmlCompat.FROM_HTML_MODE_LEGACY
                )
            )
        if (onRetry != null) {
            builder
                .setPositiveButton(R.string.retry) { _, _ -> onRetry() }
                .setNegativeButton(R.string.cancel) { _, _ -> onCancel?.invoke() }
        } else {
            builder.setPositiveButton(android.R.string.ok, null)
        }
        if (onCancel != null) {
            builder.setOnCancelListener { onCancel() }
        }
        val dialog: AlertDialog = builder.show()
        dialog.findViewById<TextView>(android.R.id.message)?.movementMethod =
            LinkMovementMethod.getInstance()
        return dialog
    }
}
