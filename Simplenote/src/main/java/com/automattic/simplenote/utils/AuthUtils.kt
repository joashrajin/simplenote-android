package com.automattic.simplenote.utils

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.simperium.Simperium
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import org.wordpress.passcodelock.AppLockManager
import java.nio.charset.StandardCharsets

object AuthUtils {
    @JvmStatic
    fun logOut(context: Context) {
        // Text shared while logged out waits for the next login, and the note list logs out on its way to the login
        // screen. That logout ends no login. One that does also drops a share that was not saved in it yet, so that
        // the share can't end up in the next account.
        val pendingShares = EntryPointAccessors.fromApplication(
            context.applicationContext,
            PendingSharesEntryPoint::class.java
        )
        attempt {
            if (pendingShares.simperium().user.hasStoredLogin()) {
                pendingShares.pendingShareStore().clear()
            }
        }

        // The data core — Simperium deauth, bucket reset/stop sequence, WordPress-token and
        // per-account preference clears — lives in AccountRepository.logout; the bridge runs it
        // to completion on the main thread before returning (see AccountStreams).
        AccountStreams.logOut(AccountStreams.accountRepository(context))

        // Resets analytics user back to 'anon' type
        attempt { AnalyticsTracker.refreshMetadata(null) }

        // Remove Passcode Lock password
        attempt { AppLockManager.getInstance().getAppLock()!!.setPassword("") }

        attempt { WidgetUtils.updateNoteWidgets(context) }

        // A shared note can have left a file behind.
        attempt { SharedNoteFile.clear(context) }
    }

    // A logout goes on with its other steps when one fails.
    private fun attempt(step: () -> Unit) {
        try {
            step()
        } catch (exception: RuntimeException) {
            AppLog.add(AppLog.Type.AUTH, "Logout step failed: ${exception.javaClass.simpleName}")
        }
    }

    /**
     * Signs in with the email and token of a `simplenote://login` link. A link without a
     * decodable email or without a token is ignored.
     */
    @JvmStatic
    fun magicLinkLogin(context: Context, uri: Uri) {
        val userEmail = extractEmailFromMagicLink(uri) ?: return
        val spToken = uri.getQueryParameter(TOKEN_QUERY)
        if (spToken.isNullOrBlank()) {
            return
        }

        if (!AccountStreams.logInWithToken(AccountStreams.accountRepository(context), userEmail, spToken)) {
            Toast.makeText(context, R.string.magic_link_general_error, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Returns the base64-encoded `email` query parameter of a login link, or null when it is
     * missing, blank or not valid base64. The link can come from any app or web page.
     */
    @JvmStatic
    fun extractEmailFromMagicLink(uri: Uri): String? {
        val userEmailEncoded = uri.getQueryParameter(EMAIL_QUERY) ?: return null
        val email = try {
            String(Base64.decode(userEmailEncoded, Base64.NO_WRAP), StandardCharsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return email.takeIf { it.isNotBlank() }
    }

    const val EMAIL_QUERY = "email"
    const val TOKEN_QUERY = "token"
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface PendingSharesEntryPoint {
    fun simperium(): Simperium
    fun pendingShareStore(): PendingShareStore
}
