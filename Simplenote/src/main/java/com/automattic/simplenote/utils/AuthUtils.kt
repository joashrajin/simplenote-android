package com.automattic.simplenote.utils

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.di.IoDispatcher
import com.simperium.Simperium
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.wordpress.passcodelock.AppLockManager
import java.nio.charset.StandardCharsets

object AuthUtils {
    @JvmStatic
    @JvmOverloads
    fun logOut(context: Context, onComplete: Runnable = Runnable {}): Job {
        val appContext = context.applicationContext
        // Text shared while logged out waits for the next login, and the note list logs out on its way to the login
        // screen. That logout ends no login. One that does also drops a share that was not saved in it yet, so that
        // the share can't end up in the next account. Capture hasStoredLogin() before deauthorization runs.
        val pendingShares = EntryPointAccessors.fromApplication(
            appContext,
            PendingSharesEntryPoint::class.java,
        )
        var shouldClearPendingShares = false
        var pendingShareStore: PendingShareStore? = null
        var ioDispatcher: CoroutineDispatcher? = null
        attempt {
            ioDispatcher = pendingShares.ioDispatcher()
        }
        attempt {
            shouldClearPendingShares = pendingShares.simperium().user?.hasStoredLogin() == true
            if (shouldClearPendingShares) {
                pendingShareStore = pendingShares.pendingShareStore()
            }
        }
        val repository = AccountStreams.accountRepository(appContext)

        // The data core — Simperium deauth, bucket reset/stop sequence, WordPress-token and
        // per-account preference clears — runs on ioDispatcher under NonCancellable (see
        // AccountStreams and SimperiumAccountRepository). Post-logout app side effects run on
        // the main thread after storage cleanup completes so widgets never read stale notes.
        return AccountStreams.logOut(
            repository = repository,
            beforeLogout = {
                withContext(NonCancellable + (ioDispatcher ?: Dispatchers.IO)) {
                    if (shouldClearPendingShares) {
                        val store = pendingShareStore
                        if (store != null) {
                            attempt { store.clear() }
                        }
                    }

                    // A shared note can have left a file behind.
                    attempt { SharedNoteFile.clear(appContext) }
                }
            },
            onComplete = {
                // Resets analytics user back to 'anon' type
                attempt { AnalyticsTracker.refreshMetadata(null) }

                // Remove Passcode Lock password
                attempt { AppLockManager.getInstance().getAppLock()?.setPassword("") }

                attempt { WidgetUtils.updateNoteWidgets(appContext) }

                onComplete.run()
            },
        )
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

    @IoDispatcher
    fun ioDispatcher(): CoroutineDispatcher
}
