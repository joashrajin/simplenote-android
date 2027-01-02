package com.automattic.simplenote

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.repositories.AccountRepository
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.IntentUtils
import com.automattic.simplenote.utils.LoginLinkRequests
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.openid.appauth.RedirectUriReceiverActivity
import java.lang.IllegalArgumentException
import java.nio.charset.StandardCharsets
import javax.inject.Inject

const val TAG = "DeepLinkActivity"

@AndroidEntryPoint
class DeepLinkActivity : AppCompatActivity() {
    @Inject lateinit var accountRepository: AccountRepository

    @Inject lateinit var notesRepository: NotesRepository

    @Inject lateinit var simperium: Simperium

    private var loginLinkDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        when (uri?.host) {
            AUTHENTICATION_SCHEME -> {
                val intent = Intent(this, RedirectUriReceiverActivity::class.java)
                intent.setData(uri)
                startActivity(intent)
            }
            VERIFIED_WEB_SCHEME -> {
                // Check if this is a password reset URL
                if (uri.path?.contains("/account/") == true && uri.path?.contains("/reset") == true) {
                    // launch the app if they tapped on a password reset link on app.simplenote.com
                    handlePasswordReset()
                } else if (startMagicLinkConfirmation(uri)) {
                    // New MagicLink: wait for the user to answer the confirmation dialog.
                    return
                }
            }
            LOGIN_SCHEME -> {
                if (queryParamContainsData(uri.query, USERNAME_KEY_QUERY) && queryParamContainsData(uri.query, AUTH_CODE_QUERY)) {
                    if (startMagicLinkConfirmation(uri)) {
                        return
                    }
                } else {
                    val intent = IntentUtils.maybeAliasedIntent(applicationContext)
                    // Any app or web page can open this link, so a missing or malformed email or
                    // token just opens the app.
                    val email = AuthUtils.extractEmailFromMagicLink(uri)
                    val token = uri.getQueryParameter(AuthUtils.TOKEN_QUERY)
                    if (email == null) {
                        Log.w(TAG, "Ignoring login link without a valid email")
                    } else if (accountRepository.isLoggedIn() &&
                        email.lowercase() != accountRepository.userEmail()?.lowercase()
                    ) {
                        intent.putExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, true)
                    } else if (isForAnotherStoredAccount(email)) {
                        Log.w(TAG, "Ignoring login link for another account while a login is stored")
                        intent.putExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, !isStoredLoginRejected())
                    } else if (token.isNullOrBlank()) {
                        Log.w(TAG, "Ignoring login link without a token")
                    } else if (accountRepository.isLoggedIn()) {
                        Log.i(TAG, "Signed in with this email already, so the link only opens the app")
                    } else if (RestoredNotes.isAwaitingSignIn(this)) {
                        // Only the token says which account this is, and restored notes wait for one.
                        Log.w(TAG, "Ignoring login link, sign in on the login screen")
                        Toast.makeText(this, R.string.restored_notes_log_in_here, Toast.LENGTH_SHORT).show()
                    } else if (hasStoredToken() && !isStoredLoginRejected()) {
                        logInIfStoredLoginIsRejected(email, uri)
                        return
                    } else {
                        confirmTokenLogin(email, uri)
                        return
                    }
                    startNotesActivity(intent)
                }
            }
            NOTE_SCHEME -> {
                handleNoteLink(uri)
                return
            }
        }
        finish()
    }

    /**
     * A stored login is unchecked after a cold start: it may work, or the server may be about to refuse it. The app
     * starts syncing as this screen resumes, so wait for the answer. The link's token is only used for a refused
     * login; with any other outcome the stored login stays.
     */
    private fun logInIfStoredLoginIsRejected(email: String, uri: Uri) {
        lifecycleScope.launch {
            withTimeoutOrNull(LOGIN_CHECK_TIMEOUT_MILLIS) {
                while (simperium.user.status == User.Status.UNKNOWN) delay(LOGIN_CHECK_INTERVAL_MILLIS)
            }
            if (isStoredLoginRejected()) {
                confirmTokenLogin(email, uri)
            } else {
                openAppAndFinish()
            }
        }
    }

    // Signed out: ask before signing in, so a link cannot silently sign the user into someone else's account.
    private fun confirmTokenLogin(email: String, uri: Uri) {
        showLoginLinkConfirmation(email) {
            LoginLinkRequests.clear(this)
            AuthUtils.magicLinkLogin(this, uri)
            openAppAndFinish()
        }
    }

    // A link that arrives while this screen still waits, for example on the login dialog, comes to this instance.
    // Start over, so that the new link is the one handled, also after a configuration change.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        finish()
        startActivity(intent)
    }

    override fun onDestroy() {
        // dismiss() does not fire the cancel listener, so a configuration change only
        // re-shows the dialog from the recreated activity's onCreate.
        loginLinkDialog?.dismiss()
        loginLinkDialog = null
        super.onDestroy()
    }

    /**
     * The link supplies its own email, which the app cannot check before signing in (a token link's
     * token alone picks the account), so the dialog only names it as the account when this app
     * recently asked for a link for that email.
     */
    private fun showLoginLinkConfirmation(email: String, logIn: () -> Unit) {
        val message = if (LoginLinkRequests.isRecentRequest(this, email)) {
            getString(R.string.login_link_confirm_message, email)
        } else {
            getString(R.string.login_link_unrequested_warning_message)
        }
        loginLinkDialog = MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setPositiveButton(R.string.log_in) { _, _ -> logIn() }
            .setNegativeButton(R.string.cancel) { _, _ -> openAppAndFinish() }
            .setOnCancelListener { openAppAndFinish() }
            .show()
    }

    private fun openAppAndFinish() {
        loginLinkDialog = null
        startNotesActivity(IntentUtils.maybeAliasedIntent(applicationContext))
        finish()
    }

    private fun startNotesActivity(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    /** Returns true while it asks the user to confirm; the activity then stays open until they answer. */
    private fun startMagicLinkConfirmation(uri: Uri?): Boolean {
        if (accountRepository.isLoggedIn()) {
            val notesIntent = IntentUtils.maybeAliasedIntent(applicationContext)
            notesIntent.putExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, true)
            notesIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(notesIntent)
            return false
        }
        val base64Username = uri?.getQueryParameter(USERNAME_KEY_QUERY)
        var decodedUsername: String? = null
        try {
            decodedUsername = base64Username?.let {
                String(Base64.decode(it, Base64.DEFAULT), StandardCharsets.UTF_8)
            }
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Problem decoding base64 username", e)
        }
        val authCode = uri?.getQueryParameter(AUTH_CODE_QUERY)
        val username = decodedUsername
        if (!username.isNullOrBlank() && !authCode.isNullOrBlank() && isForAnotherStoredAccount(username)) {
            Log.w(TAG, "Ignoring login link for another account while a login is stored")
            val notesIntent = IntentUtils.maybeAliasedIntent(applicationContext)
            notesIntent.putExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, !isStoredLoginRejected())
            startNotesActivity(notesIntent)
            return false
        } else if (!username.isNullOrBlank() && !authCode.isNullOrBlank()) {

            val intent = Intent(this, SimplenoteAuthenticationActivity::class.java)
            intent.putExtra(SimplenoteAuthenticationActivity.KEY_IS_MAGIC_LINK, true)
            intent.putExtra(SimplenoteAuthenticationActivity.KEY_MAGIC_LINK_AUTH_KEY, username)
            intent.putExtra(SimplenoteAuthenticationActivity.KEY_MAGIC_LINK_AUTH_CODE, authCode)
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
            // Signed out: ask first, as for the token link. Anyone can request a code for their own
            // account and send this link, which would otherwise sign the user in to that account.
            showLoginLinkConfirmation(username) {
                loginLinkDialog = null
                startActivity(intent)
                finish()
            }
            return true
        } else {
            Toast.makeText(
                this,
                getString(R.string.magic_link_general_error),
                Toast.LENGTH_SHORT
            ).show()

            SimplenoteAuthenticationActivity.startNotesActivity(applicationContext, false)
            return false
        }
    }

    /**
     * A stored login can count as logged out: until the server accepts it after a cold start, and after the server
     * rejects it, when it keeps the old account's token and notes until the note list logs out. A link for another
     * account opens the note list instead, so that the link's account cannot log in on top of the old notes. A login
     * that isn't rejected gets the message that an account is already logged in, as it does once it is accepted. A
     * rejected one gets no message, as the note list's warning about unsynced notes and its logout come first.
     */
    private fun isForAnotherStoredAccount(email: String): Boolean {
        val user = simperium.user
        return !accountRepository.isLoggedIn() && hasStoredToken() && !email.equals(user.email, ignoreCase = true)
    }

    // A login that ended in a password reset request stores an empty token, which is no login.
    private fun hasStoredToken(): Boolean = !simperium.user.accessToken.isNullOrEmpty()

    private fun isStoredLoginRejected(): Boolean = simperium.user.status == User.Status.NOT_AUTHORIZED

    private fun handleNoteLink(uri: Uri) {
        if (isLoggedOutWhileAccountRequired()) {
            startNotesActivity(IntentUtils.maybeAliasedIntent(applicationContext))
            finish()
            return
        }

        val noteId = extractNoteId(uri)
        if (noteId == null) {
            showOpenNoteErrorAndOpenNotesList()
            return
        }

        lifecycleScope.launch {
            val note = notesRepository.getNote(noteId)
            if (note == null) {
                showOpenNoteErrorAndOpenNotesList()
                return@launch
            }

            if (DisplayUtils.isTwoPane(this@DeepLinkActivity)) {
                val notesIntent = IntentUtils.maybeAliasedIntent(applicationContext).apply {
                    putExtra(NotesActivity.KEY_OPEN_NOTE_ID, note.simperiumKey)
                }
                startNotesActivity(notesIntent)
            } else {
                val editorIntent = Intent(this@DeepLinkActivity, NoteEditorActivity::class.java).apply {
                    putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, false)
                    putExtra(NoteEditorFragment.ARG_ITEM_ID, note.simperiumKey)
                    putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, note.isMarkdownEnabled)
                    putExtra(NoteEditorFragment.ARG_PREVIEW_ENABLED, note.isPreviewEnabled)
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(editorIntent)
            }
            finish()
        }
    }

    private fun extractNoteId(uri: Uri): String? {
        val encodedPath = uri.encodedPath ?: return null
        if (!encodedPath.startsWith("/")) {
            return null
        }
        val noteId = encodedPath.removePrefix("/")
        return if (NOTE_ID_PATTERN.matches(noteId)) noteId else null
    }

    private fun isLoggedOutWhileAccountRequired(): Boolean {
        val user = simperium.user
        return !accountRepository.isLoggedIn() &&
            PrefUtils.getBoolPref(this, PrefUtils.PREF_ACCOUNT_REQUIRED, false) &&
            user.status == User.Status.NOT_AUTHORIZED &&
            !user.hasAccessToken()
    }

    private fun showOpenNoteErrorAndOpenNotesList() {
        Toast.makeText(this, R.string.open_note_error, Toast.LENGTH_SHORT).show()
        startNotesActivity(IntentUtils.maybeAliasedIntent(applicationContext))
        finish()
    }

    private fun handlePasswordReset() {
        val intent = IntentUtils.maybeAliasedIntent(applicationContext)
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private fun queryParamContainsData(path: String?, otherString: String): Boolean =
        path?.contains(otherString, true) == true

    companion object {
        private const val AUTHENTICATION_SCHEME = "auth"
        private const val LOGIN_SCHEME = "login"
        private const val NOTE_SCHEME = "note"
        private const val VERIFIED_WEB_SCHEME = "app.simplenote.com"

        private const val USERNAME_KEY_QUERY = "email"
        private const val AUTH_CODE_QUERY = "auth_code"

        private const val LOGIN_CHECK_TIMEOUT_MILLIS = 5_000L
        private const val LOGIN_CHECK_INTERVAL_MILLIS = 100L

        private val NOTE_ID_PATTERN = Regex("^${SimplenoteLinkify.SIMPLENOTE_LINK_ID}$")
    }
}
