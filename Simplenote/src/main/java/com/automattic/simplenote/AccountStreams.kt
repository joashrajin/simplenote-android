package com.automattic.simplenote

import android.content.Context
import android.util.Log
import androidx.core.util.Consumer
import com.automattic.simplenote.repositories.AccountRepository
import com.automattic.simplenote.repositories.AccountStatus
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The coroutine seam between the Java auth entry points — Simplenote, AuthUtils, WordPressUtils,
 * SimplenoteAuthenticationActivity, ReviewAccountVerifyEmailFragment — and [AccountRepository].
 *
 * [logInWithToken] bridges callers that were synchronous on the main thread to the suspend
 * repository with the eager Main.immediate shape: launched from the main thread with no logout in
 * flight, the coroutine starts undispatched and completes inline; if a logout is in flight, it
 * suspends until logout finishes.
 *
 * [logOut] runs [AccountRepository.logout] off the main thread under NonCancellable and delivers
 * [onComplete] on the main thread once storage cleanup finishes.
 */
object AccountStreams {

    @JvmStatic
    fun accountRepository(context: Context): AccountRepository = EntryPointAccessors.fromApplication(
        context.applicationContext,
        AccountRepositoryEntryPoint::class.java,
    ).accountRepository()

    @JvmStatic
    fun logInWithToken(repository: AccountRepository, email: String?, token: String?): Boolean {
        var isSignedIn = false
        CoroutineScope(Dispatchers.Main.immediate).launch {
            isSignedIn = repository.loginWithToken(email, token)
        }
        return isSignedIn
    }

    @JvmStatic
    fun prepareSignIn(repository: AccountRepository, email: String?): Boolean {
        var isReady = false
        CoroutineScope(Dispatchers.Main.immediate).launch {
            isReady = repository.prepareSignIn(email)
        }
        return isReady
    }

    @JvmStatic
    fun finishLogout(repository: AccountRepository) {
        CoroutineScope(Dispatchers.Main.immediate).launch {
            repository.finishLogout()
        }
    }

    @JvmStatic
    @JvmOverloads
    fun logOut(
        repository: AccountRepository,
        onComplete: Runnable = Runnable {},
    ): Job = logOut(repository, beforeLogout = null, onComplete = onComplete)

    internal fun logOut(
        repository: AccountRepository,
        beforeLogout: (suspend () -> Unit)?,
        onComplete: Runnable = Runnable {},
    ): Job = CoroutineScope(Dispatchers.Main.immediate).launch {
        // While the login is still stored.
        repository.rememberLogout()
        beforeLogout?.invoke()
        repository.logout()
        onComplete.run()
    }

    /**
     * Collects [AccountRepository.accountChanges] for the life of the process, replacing the
     * never-removed AccountVerificationWatcher bucket listener. The collection runs on the main
     * thread, so [onStatus] may touch fragments — the legacy listener fired on Simperium's
     * network callback thread.
     */
    @JvmStatic
    fun watchAccountStatus(repository: AccountRepository, onStatus: Consumer<AccountStatus>) {
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            repository.accountChanges().collect { status ->
                try {
                    onStatus.accept(status)
                } catch (exception: Exception) {
                    // Bucket.notifyListeners swallowed per-listener exceptions; a throwing
                    // consumer must not kill the process-lifetime watcher either.
                    Log.e(Simplenote.TAG, "Error handling account status $status", exception)
                }
            }
        }
    }

    /** One-shot [AccountRepository.verificationStatus] read delivered on the caller's scope. */
    @JvmStatic
    fun verificationStatus(scope: CoroutineScope, repository: AccountRepository, onResult: Consumer<AccountStatus>) {
        scope.launch {
            onResult.accept(repository.verificationStatus())
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AccountRepositoryEntryPoint {
    fun accountRepository(): AccountRepository
}
