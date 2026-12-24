package com.automattic.simplenote.utils

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import com.automattic.simplenote.R
import com.simperium.android.AndroidClient
import com.simperium.android.AsyncAuthClient.USER_ACCESS_TOKEN_PREFERENCE

/**
 * A restore can sign the user out while the store holds notes that haven't synced. This remembers whose they are, so
 * they stay until someone signs in: the same account gets them synced, and any other one starts with an empty store.
 * Backed up with the notes, so that they stay together.
 */
object RestoredNotes {
    private const val PREFERENCES = "restored_notes"
    private const val KEY_EMAIL = "email"

    /** Keeps the notes for [email]. Without one, for the account already named, if any. */
    @SuppressLint("UseKtx")
    fun keep(context: Context, email: String?): Boolean =
        preferences(context).edit().putString(KEY_EMAIL, email ?: keptEmail(context).orEmpty()).commit()

    fun isKept(context: Context): Boolean = preferences(context).contains(KEY_EMAIL)

    /** Until then nothing may show or change the notes, and no logout may remove them on the way to the login. */
    fun isAwaitingSignIn(context: Context): Boolean = isKept(context) &&
        AndroidClient.sharedPreferences(context).getString(USER_ACCESS_TOKEN_PREFERENCE, null).isNullOrEmpty()

    /** Whether a sign-in as [email] has to start with an empty store. */
    fun isForAnotherAccount(context: Context, email: String?): Boolean {
        if (!isKept(context)) {
            return false
        }

        val kept = keptEmail(context)?.trim()
        return kept.isNullOrEmpty() || !kept.equals(email?.trim(), ignoreCase = true)
    }

    /** The kept email as far as it can be shown before anyone has signed in, such as j•••@example.com. */
    fun maskedEmail(context: Context): String? {
        val email = keptEmail(context)?.trim().orEmpty()
        val at = email.lastIndexOf('@')
        if (at < 1) {
            return null
        }
        return email.substring(0, email.offsetByCodePoints(0, 1)) + "•••" + email.substring(at)
    }

    /** The line that says what signing in does to the waiting notes. Without an email, any sign-in removes them. */
    fun signInNotice(context: Context): String = maskedEmail(context)
        ?.let { context.getString(R.string.restored_notes_notice, it) }
        ?: context.getString(R.string.restored_notes_notice_no_email)

    @SuppressLint("UseKtx")
    fun forget(context: Context) {
        preferences(context).edit().remove(KEY_EMAIL).apply()
    }

    private fun keptEmail(context: Context): String? = try {
        preferences(context).getString(KEY_EMAIL, null)
    } catch (_: ClassCastException) {
        null
    }

    private fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}
