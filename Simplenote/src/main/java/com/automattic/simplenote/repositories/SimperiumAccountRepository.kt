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
import com.simperium.client.Syncable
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

    init {
        backgroundWrites.onStored = ::markStoredSinceLogout
    }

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
    // entered there via Main.immediate it completes inline, and a late cancellation can never
    // leave the Simperium user authorized without a persisted session (or vice versa).
    override suspend fun loginWithToken(email: String?, token: String?) =
        withContext(NonCancellable + mainDispatcher) {
            // Before the token is there, so that nothing of the other account is sent with it.
            if (!clearLeftovers(email)) {
                return@withContext false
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
                // What a retry would clear now includes this account's data.
                if (unfinishedSteps().isNotEmpty()) {
                    saveUnfinishedSteps(emptySet())
                }
            }
            true
        }

    override suspend fun prepareSignIn(email: String?) = withContext(NonCancellable + mainDispatcher) {
        clearLeftovers(email)
    }

    override suspend fun finishLogout() = withContext(NonCancellable + mainDispatcher) {
        finishClearingAccountData()
    }

    /** Returns false while data of another account can't be cleared, which [email] must not sign in on top of. */
    private fun clearLeftovers(email: String?): Boolean {
        if (!RestoredNotes.isKept(context)) {
            finishClearingAccountData()
        } else if (RestoredNotes.isForAnotherAccount(context, email)) {
            AppLog.add(Type.SYNC, "Removed restored notes of another account")
            clearAccountData()
        } else {
            // What a failed removal left is this account's own.
            saveUnfinishedSteps(emptySet())
        }

        val isCleared = simperium.user?.hasStoredLogin() == true || unfinishedSteps().none { it in bucketResets() }
        if (!isCleared) {
            AppLog.add(Type.AUTH, "Refused a sign-in over data that couldn't be cleared")
        }
        return isCleared
    }

    private fun finishClearingAccountData() {
        val unfinished = unfinishedSteps()
        if (unfinished.isEmpty() || simperium.user?.hasStoredLogin() == true || RestoredNotes.isKept(context)) {
            return
        }

        // A bucket stored in since the logout holds something of the user's that a reset would lose.
        val due = unfinished - storedSinceLogout()
        var failed = emptySet<String>()
        val resets = bucketResets().filterKeys { it in due }
        if (resets.isNotEmpty()) {
            backgroundWrites.discardDuring { failed = run(resets) }
        }
        saveUnfinishedSteps(unfinished - due + failed + run(cleanups().filterKeys { it in due }))
    }

    override suspend fun logout() = withContext(NonCancellable + mainDispatcher) {
        simperium.deauthorizeUser()
        clearAccountData()
        if (!WordPressTokenStore.from(context).clearTokenWithRetry()) {
            AppLog.add(Type.AUTH, "Unable to clear WordPress token during logout")
        }
        RestoredNotes.forget(context)
    }

    // Each step runs whatever the ones before it did. The failed ones, or all of them if the process dies in the
    // middle, are kept for the next start or sign-in to run again.
    private fun clearAccountData() {
        val resets = bucketResets()
        val cleanups = cleanups()
        AndroidClient.sharedPreferences(context).edit { remove(KEY_STORED_SINCE_LOGOUT) }
        saveUnfinishedSteps(resets.keys + cleanups.keys)

        var failed = emptySet<String>()
        backgroundWrites.discardDuring { failed = run(resets) }

        attempt { accountBucket.stop() }
        AppLog.add(Type.SYNC, "Stopped account bucket (AuthUtils)")
        attempt { notesBucket.stop() }
        AppLog.add(Type.SYNC, "Stopped note bucket (AuthUtils)")
        attempt { tagsBucket.stop() }
        AppLog.add(Type.SYNC, "Stopped tag bucket (AuthUtils)")
        attempt { preferencesBucket.stop() }
        AppLog.add(Type.SYNC, "Stopped preference bucket (AuthUtils)")

        saveUnfinishedSteps(failed + run(cleanups))
    }

    private fun bucketResets(): Map<String, () -> Unit> = linkedMapOf(
        "reset_account" to { accountBucket.reset() },
        STEP_RESET_NOTES to { notesBucket.reset() },
        STEP_RESET_TAGS to { tagsBucket.reset() },
        "reset_preferences" to { preferencesBucket.reset() },
    )

    private fun cleanups(): Map<String, () -> Unit> = linkedMapOf(
        // Left behind only if the app was killed in the middle of a backup.
        "login_copy" to { SimplenoteBackupAgent.clearLoginCopy(context) },
        "wordpress_sites" to {
            PreferenceManager.getDefaultSharedPreferences(context).edit { remove(PrefUtils.PREF_WORDPRESS_SITES) }
        },
        "scroll_positions" to {
            context.getSharedPreferences(SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE).edit { clear() }
        },
        "sync_times" to {
            context.getSharedPreferences(SYNC_TIME_PREFERENCES, Context.MODE_PRIVATE).edit { clear() }
        },
    )

    /** Returns the names of the steps that failed. */
    private fun run(steps: Map<String, () -> Unit>): Set<String> = steps.filterValues { !attempt(it) }.keys.toSet()

    private fun attempt(step: () -> Unit): Boolean = try {
        step()
        true
    } catch (exception: RuntimeException) {
        AppLog.add(Type.AUTH, "Logout step failed: ${exception.javaClass.simpleName}")
        false
    }

    private fun unfinishedSteps(): Set<String> =
        AndroidClient.sharedPreferences(context).getStringSet(KEY_UNFINISHED_LOGOUT, null).orEmpty()

    private fun storedSinceLogout(): Set<String> =
        AndroidClient.sharedPreferences(context).getStringSet(KEY_STORED_SINCE_LOGOUT, null).orEmpty()

    // Committed, so that a note stored after this can't meet an older list of steps in a new process.
    private fun saveUnfinishedSteps(steps: Set<String>) {
        AndroidClient.sharedPreferences(context).edit(commit = true) {
            if (steps.isEmpty()) {
                remove(KEY_UNFINISHED_LOGOUT)
                remove(KEY_STORED_SINCE_LOGOUT)
            } else {
                putStringSet(KEY_UNFINISHED_LOGOUT, steps)
            }
        }
    }

    private fun markStoredSinceLogout(entity: Syncable) {
        val step = when (entity) {
            is Note -> STEP_RESET_NOTES
            is Tag -> STEP_RESET_TAGS
            else -> return
        }
        if (step in unfinishedSteps() && step !in storedSinceLogout()) {
            AndroidClient.sharedPreferences(context).edit(commit = true) {
                putStringSet(KEY_STORED_SINCE_LOGOUT, storedSinceLogout() + step)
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
        const val KEY_UNFINISHED_LOGOUT = "unfinished_logout"
        const val KEY_STORED_SINCE_LOGOUT = "stored_since_logout"

        const val STEP_RESET_NOTES = "reset_notes"
        const val STEP_RESET_TAGS = "reset_tags"
    }
}
