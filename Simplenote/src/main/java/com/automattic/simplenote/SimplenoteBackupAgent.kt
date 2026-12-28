package com.automattic.simplenote

import android.annotation.SuppressLint
import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.preference.PreferenceManager
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.WordPressTokenStore
import com.simperium.android.AndroidClient
import com.simperium.android.AsyncAuthClient.USER_ACCESS_TOKEN_PREFERENCE
import com.simperium.android.AsyncAuthClient.USER_EMAIL_PREFERENCE
import com.simperium.android.DatabaseMaintenance
import org.wordpress.passcodelock.PasscodePreferenceStore
import java.io.File
import java.io.IOException

open class SimplenoteBackupAgent : BackupAgent() {
    override fun onBackup(
        oldState: ParcelFileDescriptor?,
        data: BackupDataOutput,
        newState: ParcelFileDescriptor
    ) {
    }

    override fun onRestore(
        data: BackupDataInput,
        appVersionCode: Int,
        newState: ParcelFileDescriptor
    ) {
    }

    override fun onFullBackup(data: FullBackupDataOutput?) {
        val tokenPrepared = WordPressTokenStore.from(this).prepareForBackup()
        val passcode = PasscodePreferenceStore.from(this)
        val passcodePrepared = passcode.prepareForBackup()
        if (!tokenPrepared || !passcodePrepared) {
            throw IOException("Unable to scrub sensitive preferences before backup")
        }
        if (!copyLogin(passcode)) {
            throw IOException("Unable to copy the login for backup")
        }

        try {
            DatabaseMaintenance.whileFileIsRead { super.onFullBackup(data) }
        } finally {
            clearLoginCopy(this)
        }
    }

    override fun onRestoreFile(
        data: ParcelFileDescriptor?,
        size: Long,
        destination: File?,
        type: Int,
        mode: Long,
        mtime: Long
    ) {
        // 2.40 backed up Simperium's preferences. The rules drop that file on restore, so restore it as the copy.
        val target = if (destination?.name == SIMPERIUM_FILE && destination.parentFile?.name == "shared_prefs") {
            File(destination.parentFile, "$LOGIN_COPY.xml")
        } else {
            destination
        }
        super.onRestoreFile(data, size, target, type, mode, mtime)
    }

    @SuppressLint("UseKtx")
    override fun onRestoreFinished() {
        super.onRestoreFinished()

        // A choice that waited for the server belongs to the device that was backed up.
        PreferenceManager.getDefaultSharedPreferences(this).edit()
            .remove(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED).commit()

        if (!WordPressTokenStore.from(this).clearTokenWithRetry()) {
            Log.e(TAG, "Unable to clear the restored WordPress token")
        }

        val passcode = PasscodePreferenceStore.from(this)
        if (!restoreLogin(hasPasscode = passcode.hasPasswordInEitherStore())) {
            // A login that could not be removed stays behind the restored passcode.
            Log.e(TAG, "Unable to restore the login")
            return
        }
        if (!passcode.clearPasscodeWithRetry()) {
            Log.e(TAG, "Unable to clear the restored passcode")
        }
    }

    // The rules keep Simperium's preferences out of every backup. What travels is a copy: the login, or with a
    // passcode only the email, so that notes restored signed out can wait for their account.
    @SuppressLint("UseKtx")
    private fun copyLogin(passcode: PasscodePreferenceStore): Boolean {
        val login = AndroidClient.sharedPreferences(this)
        val copy = loginCopy(this).edit().clear()
        val keys = when {
            // A sign-in that didn't finish leaves an email without a token, which isn't the notes' account.
            RestoredNotes.isAwaitingSignIn(this) -> emptyList()
            passcode.getPassword() == null -> LOGIN_KEYS
            else -> listOf(USER_EMAIL_PREFERENCE)
        }
        keys.forEach { copy.putString(it, login.getString(it, null)) }
        return copy.commit()
    }

    @SuppressLint("UseKtx")
    private fun restoreLogin(hasPasscode: Boolean): Boolean {
        val copy = loginCopy(this)
        val login = AndroidClient.sharedPreferences(this)
        val copiedEmail = copy.getString(USER_EMAIL_PREFERENCE, null)
        val restored = when {
            // A 2.40 backup brings its passcode, and an install restored over may have one. Sign out, so the
            // restored notes never open without it.
            hasPasscode -> signOutKeepingNotes(copiedEmail)
            copy.contains(USER_ACCESS_TOKEN_PREFERENCE) -> {
                val editor = login.edit()
                LOGIN_KEYS.forEach { editor.putString(it, copy.getString(it, null)) }
                editor.commit().also { if (it) RestoredNotes.forget(this) }
            }
            // Backed up with a passcode.
            copiedEmail != null -> signOutKeepingNotes(copiedEmail)
            // Backed up while its notes were already waiting.
            RestoredNotes.isKept(this) -> signOutKeepingNotes(null)
            else -> true
        }
        clearLoginCopy(this)
        return restored
    }

    @SuppressLint("UseKtx")
    private fun signOutKeepingNotes(email: String?): Boolean {
        // Without any account there is nobody to keep the notes for.
        val hasAccount = email != null || RestoredNotes.isKept(this) ||
            PrefUtils.getBoolPref(this, PrefUtils.PREF_ACCOUNT_REQUIRED, false)
        if (hasAccount) {
            // Installs from before 1.5.6 lack this, and would never be sent to the login screen.
            val isRequired = PreferenceManager.getDefaultSharedPreferences(this).edit()
                .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, true).commit()
            if (!isRequired || !RestoredNotes.keep(this, email)) return false
        }

        val login = AndroidClient.sharedPreferences(this).edit()
        LOGIN_KEYS.forEach { login.remove(it) }
        return login.commit()
    }

    companion object {
        private const val TAG = "SimplenoteBackupAgent"
        private const val SIMPERIUM_FILE = "simperium.xml"
        private const val LOGIN_COPY = "backup_login"
        private val LOGIN_KEYS = listOf(USER_ACCESS_TOKEN_PREFERENCE, USER_EMAIL_PREFERENCE)

        private fun loginCopy(context: Context): SharedPreferences =
            context.getSharedPreferences(LOGIN_COPY, Context.MODE_PRIVATE)

        /** Empties the copy of the login that only exists while a backup or a restore is running. */
        @SuppressLint("UseKtx")
        fun clearLoginCopy(context: Context): Boolean = loginCopy(context).edit().clear().commit()
    }
}
