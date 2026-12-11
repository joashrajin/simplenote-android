package com.automattic.simplenote.analytics

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.automattic.android.tracks.TracksClient
import com.automattic.android.tracks.TracksClient.NosaraUserType
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

class AnalyticsTrackerNosara(private val context: Context) : AnalyticsTracker.Tracker {

    private var userName: String? = null
    private var anonID: String? = null
    private val nosaraClient: TracksClient? = TracksClient.getClient(context)

    private fun clearAnonID() {
        anonID = null
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        if (preferences.contains(TRACKS_ANON_ID)) {
            preferences.edit {
                remove(TRACKS_ANON_ID)
            }
        }
    }

    private fun getAnonID(): String? {
        if (anonID == null) {
            val preferences = PreferenceManager.getDefaultSharedPreferences(context)
            anonID = preferences.getString(TRACKS_ANON_ID, null)
        }
        return anonID
    }

    private fun generateNewAnonID(): String {
        val uuid = UUID.randomUUID().toString()
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        preferences.edit {
            putString(TRACKS_ANON_ID, uuid)
        }
        anonID = uuid
        return uuid
    }

    override fun track(stat: AnalyticsTracker.Stat, category: String?, label: String?) {
        track(stat, category, label, null)
    }

    override fun track(
        stat: AnalyticsTracker.Stat,
        category: String?,
        label: String?,
        properties: Map<String, *>?
    ) {
        val client = nosaraClient ?: return

        val eventName = stat.name.lowercase(Locale.ROOT)

        val user: String
        val userType: NosaraUserType
        val currentUserName = userName
        if (currentUserName != null) {
            user = currentUserName
            userType = NosaraUserType.SIMPLENOTE
        } else {
            // This is just a security checks since the anonID is already available here.
            // refresh metadata is called on login/logout/startup and it loads/generates the anonId when necessary.
            user = getAnonID() ?: generateNewAnonID()
            userType = NosaraUserType.ANON
        }

        if (properties != null) {
            client.track(EVENTS_PREFIX + eventName, JSONObject(properties), user, userType)
        } else {
            client.track(EVENTS_PREFIX + eventName, user, userType)
        }
    }

    override fun refreshMetadata(username: String?) {
        val client = nosaraClient ?: return

        if (!username.isNullOrEmpty()) {
            userName = username
            val currentAnonID = getAnonID()
            if (currentAnonID != null) {
                client.trackAliasUser(username, currentAnonID, NosaraUserType.SIMPLENOTE)
                clearAnonID()
            }
        } else {
            userName = null
            if (getAnonID() == null) {
                generateNewAnonID()
            }
        }
    }

    override fun flush() {
        nosaraClient?.flush()
    }

    companion object {
        private const val TRACKS_ANON_ID = "nosara_tracks_anon_id"
        private const val EVENTS_PREFIX = "spandroid_"
    }
}
