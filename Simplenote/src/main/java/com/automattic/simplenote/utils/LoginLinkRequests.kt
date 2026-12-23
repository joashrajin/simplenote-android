package com.automattic.simplenote.utils

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import java.util.Locale

/**
 * Remembers the email this app last asked the server to send a login link or code to. A login
 * link carries its email as plain data that is not tied to its token, so DeepLinkActivity only
 * shows that email as the account to sign in to when it matches a recent request from this app.
 */
object LoginLinkRequests {
    const val PREF_LOGIN_LINK_REQUEST_EMAIL = "pref_key_login_link_request_email"
    const val PREF_LOGIN_LINK_REQUEST_TIME = "pref_key_login_link_request_time"

    /** How long after a request a link for the same email counts as requested from this app. */
    const val MAX_REQUEST_AGE_MILLIS = 30 * 60 * 1000L

    @JvmStatic
    @JvmOverloads
    fun record(context: Context, email: String, now: Long = System.currentTimeMillis()) {
        prefs(context).edit {
            putString(PREF_LOGIN_LINK_REQUEST_EMAIL, normalize(email))
            putLong(PREF_LOGIN_LINK_REQUEST_TIME, now)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun isRecentRequest(context: Context, email: String, now: Long = System.currentTimeMillis()): Boolean {
        val prefs = prefs(context)
        val requestedEmail = prefs.getString(PREF_LOGIN_LINK_REQUEST_EMAIL, null) ?: return false
        val age = now - prefs.getLong(PREF_LOGIN_LINK_REQUEST_TIME, 0L)
        return requestedEmail == normalize(email) && age in 0..MAX_REQUEST_AGE_MILLIS
    }

    /** Whether a link that this app asked for recently can still arrive, for any email. */
    fun hasRecentRequest(context: Context, now: Long = System.currentTimeMillis()): Boolean =
        prefs(context).getString(PREF_LOGIN_LINK_REQUEST_EMAIL, null)
            ?.let { email -> isRecentRequest(context, email, now) } == true

    @JvmStatic
    fun clear(context: Context) {
        prefs(context).edit {
            remove(PREF_LOGIN_LINK_REQUEST_EMAIL)
            remove(PREF_LOGIN_LINK_REQUEST_TIME)
        }
    }

    private fun normalize(email: String) = email.trim().lowercase(Locale.ROOT)

    private fun prefs(context: Context): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
}
