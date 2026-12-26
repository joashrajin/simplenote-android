package com.automattic.simplenote.repositories

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.Simplenote.Companion.SCROLL_POSITION_PREFERENCES
import com.automattic.simplenote.Simplenote.Companion.SYNC_TIME_PREFERENCES
import com.automattic.simplenote.SimplenoteBackupAgent
import com.automattic.simplenote.di.IoDispatcher
import com.automattic.simplenote.di.MainDispatcher
import com.automattic.simplenote.models.Account
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AppLog.Type
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.WordPressTokenStore
import com.automattic.simplenote.utils.hasStoredLogin
import com.simperium.Simperium
import com.simperium.android.AndroidClient
import com.simperium.android.AsyncAuthClient.USER_ACCESS_TOKEN_PREFERENCE
import com.simperium.android.AsyncAuthClient.USER_EMAIL_PREFERENCE
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.User
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject

class SimperiumAccountRepository @Inject constructor(
    private val simperium: Simperium,
    private val accountBucket: Bucket<Account>,
    private val notesBucket: Bucket<Note>,
    private val tagsBucket: Bucket<Tag>,
    private val preferencesBucket: Bucket<Preferences>,
    private val backgroundWrites: BackgroundWrites,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @MainDispatcher private val mainDispatcher: CoroutineDispatcher,
    @ApplicationContext private val context: Context,
) : AccountRepository {

    private val authMutex = Mutex()

    override fun session(): UserSession {
        val currentUser = simperium.user ?: return UserSession.UnauthorizedUser

        return when (currentUser.email != null && !currentUser.needsAuthorization()) {
            true -> UserSession.AuthorizedUser(currentUser)
            false -> UserSession.UnauthorizedUser
        }
    }

    override fun isLoggedIn(): Boolean {
        val user = simperium.user
        return user != null && user.status == User.Status.AUTHORIZED
    }

    override fun userEmail(): String? = simperium.user?.email

    // NonCancellable + main: every legacy caller ran this synchronously on the main thread, so
    // entered there via Main.immediate with no logout in flight it completes inline, and a late
    // cancellation can never leave the Simperium user authorized without a persisted session (or
    // vice versa). Serialized with logout via authMutex so a new login waits for an in-flight
    // logout to finish before authorizing the next account.
    override suspend fun loginWithToken(email: String?, token: String?) =
        withContext(NonCancellable + mainDispatcher) {
            authMutex.withLock {
                // Before the token is there, so that nothing of the other account is sent with it.
                if (!clearLeftovers(email)) {
                    return@withLock false
                }

                // Manually authorize the user with Simperium
                val user = simperium.user
                user.accessToken = token
                user.email = email
                user.status = User.Status.AUTHORIZED

                // Store the user data in Simperium shared preferences
                AndroidClient.sharedPreferences(context).edit {
                    putString(USER_ACCESS_TOKEN_PREFERENCE, user.accessToken)
                    putString(USER_EMAIL_PREFERENCE, user.email)
                }
                if (!token.isNullOrEmpty()) {
                    RestoredNotes.forget(context)
                    // A repeat would now clear this account's data.
                    setLogoutUnfinished(false)
                }
                true
            }
        }

    override suspend fun prepareSignIn(email: String?) = withContext(NonCancellable + mainDispatcher) {
        authMutex.withLock {
            clearLeftovers(email)
        }
    }

    override suspend fun finishLogout() {
        withContext(NonCancellable + mainDispatcher) {
            authMutex.withLock {
                finishClearingAccountData()
            }
        }
    }

    override suspend fun rememberLogout() = withContext(NonCancellable + mainDispatcher) {
        markLogoutUnfinished()
    }

    /** Returns false while data of another account can't be cleared, which [email] must not sign in on top of. */
    private fun clearLeftovers(email: String?): Boolean {
        val isCleared = when {
            !RestoredNotes.isKept(context) -> finishClearingAccountData()
            RestoredNotes.isForAnotherAccount(context, email) -> {
                AppLog.add(Type.SYNC, "Removed restored notes of another account")
                clearAccountData()
            }
            // Removing another account's data was cut short after this account's notes: finish it, so that they are
            // downloaded again in full.
            isLogoutUnfinished() && notesBucket.count() == 0 -> clearAccountData()
            else -> {
                setLogoutUnfinished(false)
                true
            }
        }
        if (!isCleared) {
            AppLog.add(Type.AUTH, "Refused a sign-in over data that couldn't be cleared")
        }
        return isCleared
    }

    /** Runs an unfinished logout again. Returns false if a bucket still can't be cleared. */
    private fun finishClearingAccountData(): Boolean = !isLogoutUnfinished() ||
        simperium.user?.hasStoredLogin() == true ||
        RestoredNotes.isKept(context) ||
        clearAccountData()

    override suspend fun logout() = withContext(NonCancellable + ioDispatcher) {
        authMutex.withLock {
            // The login screen logs out too, when there is no login to end.
            if (simperium.user?.hasStoredLogin() == true) {
                // First, and committed: after a logout that was cut short, this would count in the next account
                PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) {
                    remove(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED)
                }
            }
            simperium.deauthorizeUser()
            clearAccountData()
            RestoredNotes.forget(context)
        }
    }

    // Each step runs whatever the others do. Returns false if a bucket couldn't be cleared.
    private fun clearAccountData(): Boolean {
        markLogoutUnfinished()

        var areBucketsCleared = false
        backgroundWrites.discardDuring {
            areBucketsCleared = runAll(
                { accountBucket.reset() },
                { notesBucket.reset() },
                { tagsBucket.reset() },
                { preferencesBucket.reset() },
            )
        }

        attempt { accountBucket.stop() }
        AppLog.add(Type.SYNC, "Stopped account bucket (AuthUtils)")
        attempt { notesBucket.stop() }
        AppLog.add(Type.SYNC, "Stopped note bucket (AuthUtils)")
        attempt { tagsBucket.stop() }
        AppLog.add(Type.SYNC, "Stopped tag bucket (AuthUtils)")
        attempt { preferencesBucket.stop() }
        AppLog.add(Type.SYNC, "Stopped preference bucket (AuthUtils)")

        val isCleanedUp = runAll(
            // Left behind only if the app was killed in the middle of a backup.
            { SimplenoteBackupAgent.clearLoginCopy(context) },
            {
                if (!WordPressTokenStore.from(context).clearTokenWithRetry()) {
                    AppLog.add(Type.AUTH, "Unable to clear WordPress token during logout")
                    error("WordPress token kept")
                }
            },
            {
                PreferenceManager.getDefaultSharedPreferences(context)
                    .edit { remove(PrefUtils.PREF_WORDPRESS_SITES) }
            },
            { context.getSharedPreferences(SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE).edit { clear() } },
            { context.getSharedPreferences(SYNC_TIME_PREFERENCES, Context.MODE_PRIVATE).edit { clear() } },
        )
        if (areBucketsCleared && isCleanedUp) {
            setLogoutUnfinished(false)
        }
        return areBucketsCleared
    }

    // Only where nothing can be written while signed out may a logout be repeated later.
    private fun markLogoutUnfinished() {
        if (isAccountRequired()) {
            setLogoutUnfinished(true)
        }
    }

    private fun runAll(vararg steps: () -> Unit): Boolean = steps.map { attempt(it) }.all { it }

    private fun attempt(step: () -> Unit): Boolean = try {
        step()
        true
    } catch (exception: RuntimeException) {
        AppLog.add(Type.AUTH, "Logout step failed: ${exception.javaClass.simpleName}")
        false
    }

    private fun isAccountRequired(): Boolean = PreferenceManager.getDefaultSharedPreferences(context)
        .getBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)

    private fun isLogoutUnfinished(): Boolean =
        AndroidClient.sharedPreferences(context).getBoolean(KEY_LOGOUT_UNFINISHED, false)

    // Committed, so that a new process can't read an older value.
    private fun setLogoutUnfinished(isUnfinished: Boolean) {
        if (isUnfinished != isLogoutUnfinished()) {
            AndroidClient.sharedPreferences(context).edit(commit = true) {
                if (isUnfinished) putBoolean(KEY_LOGOUT_UNFINISHED, true) else remove(KEY_LOGOUT_UNFINISHED)
            }
        }
    }

    override fun accountChanges(): Flow<AccountStatus> = callbackFlow {
        val listener = Bucket.OnNetworkChangeListener<Account> { bucket, type, key ->
            statusFor(bucket, type, key)?.let { trySend(it) }
        }
        accountBucket.addOnNetworkChangeListener(listener)
        awaitClose {
            accountBucket.removeOnNetworkChangeListener(listener)
        }
        // Only the latest verification state matters to the dialog surface, and
        // distinctUntilChanged reproduces the watcher's only-on-change notifications.
    }.buffer(Channel.CONFLATED).flowOn(ioDispatcher).distinctUntilChanged()

    override suspend fun verificationStatus(): AccountStatus = withContext(ioDispatcher) {
        val email = userEmail() ?: return@withContext AccountStatus.Unknown
        val account = try {
            accountBucket.get(Account.KEY_EMAIL_VERIFICATION)
        } catch (exception: BucketObjectMissingException) {
            return@withContext AccountStatus.Unknown
        }

        when {
            account.hasVerifiedEmail(email) -> AccountStatus.Verified
            else -> AccountStatus.Unverified(account.hasSentEmail(email))
        }
    }

    // The AccountVerificationWatcher.onNetworkChange decision table, returning null where the
    // watcher returned without updating state. Runs on the bucket's callback thread, as before.
    private fun statusFor(bucket: Bucket<Account>, type: Bucket.ChangeType, key: String?): AccountStatus? {
        // If the key for email verification is removed, the status is changed to UNVERIFIED immediately
        if (type == Bucket.ChangeType.REMOVE && Account.KEY_EMAIL_VERIFICATION == key) {
            return AccountStatus.Unverified(hasSentEmail = false)
        }

        val email = userEmail()
        if (!isValidChangeType(type, key) || email == null) {
            return null
        }

        // When a network change of type INDEX, INSERT or MODIFY is received, the account bucket
        // finished indexing or the account changed; either way re-read the verification state.
        val account = try {
            bucket.get(Account.KEY_EMAIL_VERIFICATION)
        } catch (exception: BucketObjectMissingException) {
            AppLog.add(Type.SYNC, "Account for email verification is missing")
            return null
        }

        return when {
            account.hasVerifiedEmail(email) -> AccountStatus.Verified
            else -> AccountStatus.Unverified(account.hasSentEmail(email))
        }
    }

    private fun isValidChangeType(type: Bucket.ChangeType, key: String?): Boolean =
        type == Bucket.ChangeType.INDEX ||
            (type == Bucket.ChangeType.INSERT && Account.KEY_EMAIL_VERIFICATION == key) ||
            (type == Bucket.ChangeType.MODIFY && Account.KEY_EMAIL_VERIFICATION == key)

    private companion object {
        // Kept with the login, which no backup copies.
        const val KEY_LOGOUT_UNFINISHED = "logout_unfinished"
    }
}
