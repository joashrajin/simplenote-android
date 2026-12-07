package com.automattic.simplenote.utils

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.analytics.AnalyticsTracker
import org.wordpress.passcodelock.AppLockManager
import java.nio.charset.StandardCharsets

object AuthUtils {
    @JvmStatic
    fun logOut(context: Context) {
        // The data core — Simperium deauth, bucket reset/stop sequence, WordPress-token and
        // per-account preference clears — lives in AccountRepository.logout; the bridge runs it
        // to completion on the main thread before returning (see AccountStreams).
        AccountStreams.logOut(AccountStreams.accountRepository(context))

        // Resets analytics user back to 'anon' type
        AnalyticsTracker.refreshMetadata(null)

        // Remove Passcode Lock password
        AppLockManager.getInstance().getAppLock()!!.setPassword("")

        WidgetUtils.updateNoteWidgets(context)
    }

    @JvmStatic
    fun magicLinkLogin(context: Context, uri: Uri) {
        val userEmail = extractEmailFromMagicLink(uri)
        val spToken = uri.getQueryParameter("token")

        AccountStreams.logInWithToken(AccountStreams.accountRepository(context), userEmail, spToken)
    }

    @JvmStatic
    fun extractEmailFromMagicLink(uri: Uri): String {
        val userEmailEncoded = uri.getQueryParameter("email")
        return String(Base64.decode(userEmailEncoded, Base64.NO_WRAP), StandardCharsets.UTF_8)
    }
}
