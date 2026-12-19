package com.automattic.simplenote.analytics

import androidx.annotation.VisibleForTesting
import com.automattic.simplenote.Simplenote

object AnalyticsTracker {
    // Kotlin reaches Simplenote.analyticsIsEnabled through its companion, which a static mock cannot intercept.
    @VisibleForTesting
    @Volatile
    internal var isAnalyticsEnabled: () -> Boolean = { Simplenote.analyticsIsEnabled() }

    private val LOCK = Any()
    private val TRACKERS = ArrayList<Tracker>()
    private var pendingUsername: String? = null
    private var hasPendingMetadata: Boolean = false

    const val CATEGORY_NOTE = "note"
    const val CATEGORY_LINK = "link"
    const val CATEGORY_SEARCH = "search"
    const val CATEGORY_SETTING = "setting"
    const val CATEGORY_TAG = "tag"
    const val CATEGORY_USER = "user"
    const val CATEGORY_WIDGET = "widget"

    @JvmStatic
    fun registerTracker(tracker: Tracker?) {
        synchronized(LOCK) {
            if (tracker != null) {
                TRACKERS.add(tracker)
            }
        }
    }

    @JvmStatic
    fun track(stat: Stat, category: String?, label: String?) {
        trackIfEnabled { tracker -> tracker.track(stat, category, label, null) }
    }

    @JvmStatic
    fun track(stat: Stat, category: String?, label: String?, properties: Map<String, *>?) {
        trackIfEnabled { tracker -> tracker.track(stat, category, label, properties) }
    }

    @JvmStatic
    fun refreshMetadata(username: String?) {
        val enabled = isAnalyticsEnabled()
        synchronized(LOCK) {
            pendingUsername = username
            hasPendingMetadata = true

            if (enabled) {
                applyPendingMetadataLocked()
            }
        }
    }

    @JvmStatic
    fun flush() {
        if (!isAnalyticsEnabled()) {
            return
        }

        synchronized(LOCK) {
            for (tracker in TRACKERS) {
                tracker.flush()
            }
        }
    }

    @JvmStatic
    fun track(stat: Stat) {
        trackIfEnabled { tracker -> tracker.track(stat, null, null) }
    }

    @JvmStatic
    fun track(stat: Stat, properties: Map<String, *>?) {
        trackIfEnabled { tracker -> tracker.track(stat, null, null, properties) }
    }

    private fun trackIfEnabled(action: (Tracker) -> Unit) {
        if (!isAnalyticsEnabled()) {
            return
        }

        synchronized(LOCK) {
            applyPendingMetadataLocked()
            for (tracker in TRACKERS) {
                action(tracker)
            }
        }
    }

    private fun applyPendingMetadataLocked() {
        if (!hasPendingMetadata || TRACKERS.isEmpty()) {
            return
        }

        for (tracker in TRACKERS) {
            tracker.refreshMetadata(pendingUsername)
        }

        pendingUsername = null
        hasPendingMetadata = false
    }

    enum class Stat {
        EDITOR_NOTE_CREATED,
        EDITOR_NOTE_DELETED,
        EDITOR_NOTE_RESTORED,
        EDITOR_ACTIVITIES_ACCESSED,
        EDITOR_CHECKLIST_INSERTED,
        EDITOR_COLLABORATORS_ACCESSED,
        EDITOR_VERSIONS_ACCESSED,
        EDITOR_NOTE_PUBLISHED,
        EDITOR_NOTE_UNPUBLISHED,
        EDITOR_NOTE_PUBLISHED_URL_PRESSED,
        EDITOR_NOTE_CONTENT_SHARED,
        EDITOR_NOTE_EDITED,
        EDITOR_EMAIL_TAG_ADDED,
        EDITOR_EMAIL_TAG_REMOVED,
        EDITOR_TAG_ADDED,
        COLLABORATOR_ADDED,
        COLLABORATOR_REMOVED,
        EDITOR_TAG_REMOVED,
        EDITOR_NOTE_PINNED,
        EDITOR_NOTE_UNPINNED,
        LIST_NOTE_CREATED,
        LIST_NOTE_DELETED,
        LIST_TRASH_EMPTIED,
        LIST_NOTES_SEARCHED,
        LIST_TAG_VIEWED,
        LIST_NOTE_OPENED,
        LIST_TRASH_VIEWED,
        SETTINGS_PINLOCK_ENABLED,
        SETTINGS_LIST_CONDENSED_ENABLED,
        SETTINGS_ALPHABETICAL_SORT_ENABLED,
        SETTINGS_MARKDOWN_ENABLED,
        SETTINGS_THEME_UPDATED,
        SETTINGS_IMPORT_NOTES,
        SIDEBAR_SIDEBAR_PANNED,
        SIDEBAR_BUTTON_PRESSED,
        TAG_ROW_RENAMED,
        TAG_ROW_DELETED,
        TAG_CELL_PRESSED,
        TAG_MENU_RENAMED,
        TAG_MENU_DELETED,
        TAG_EDITOR_ACCESSED,
        RATINGS_SAW_PROMPT,
        RATINGS_RATED_APP,
        RATINGS_FEEDBACK_SCREEN_OPENED,
        RATINGS_DECLINED_TO_RATE_APP,
        RATINGS_LIKED_APP,
        RATINGS_DISLIKED_APP,
        RATINGS_FEEDBACK_SENT,
        RATINGS_FEEDBACK_CANCELED,
        ONE_PASSWORD_FAILED,
        ONE_PASSWORD_LOGIN,
        ONE_PASSWORD_SIGNUP,
        USER_ACCOUNT_CREATED,
        USER_ACCOUNT_DELETE_REQUESTED,
        USER_SIGNED_IN,
        USER_SIGNED_OUT,
        APPLICATION_OPENED,
        APPLICATION_CLOSED,
        WPCC_BUTTON_PRESSED,
        WPCC_LOGIN_SUCCEEDED,
        WPCC_LOGIN_FAILED,
        NOTE_SHARED_TO_WORDPRESS,
        NOTE_LIST_WIDGET_BUTTON_TAPPED,
        NOTE_LIST_WIDGET_DELETED,
        NOTE_LIST_WIDGET_FIRST_ADDED,
        NOTE_LIST_WIDGET_LAST_DELETED,
        NOTE_LIST_WIDGET_NOTE_TAPPED,
        NOTE_LIST_WIDGET_TAPPED,
        NOTE_LIST_WIDGET_SIGN_IN_TAPPED,
        NOTE_WIDGET_DELETED,
        NOTE_WIDGET_FIRST_ADDED,
        NOTE_WIDGET_LAST_DELETED,
        NOTE_WIDGET_NOTE_NOT_FOUND_TAPPED,
        NOTE_WIDGET_NOTE_TAPPED,
        NOTE_WIDGET_SIGN_IN_TAPPED,
        RECENT_SEARCH_TAPPED,
        SEARCH_EMPTY_TAPPED,
        SEARCH_MATCH_TAPPED,
        INTERNOTE_LINK_COPIED,
        INTERNOTE_LINK_CREATED,
        INTERNOTE_LINK_TAPPED,
        VERIFICATION_CONFIRM_BUTTON_TAPPED,
        VERIFICATION_CHANGE_EMAIL_BUTTON_TAPPED,
        VERIFICATION_RESEND_EMAIL_BUTTON_TAPPED,
        VERIFICATION_DISMISSED,
        SETTINGS_SEARCH_SORT_MODE,
        USER_REQUESTED_LOGIN_LINK,
        USER_CONFIRMED_LOGIN_LINK,
    }

    interface Tracker {
        fun track(stat: Stat, category: String?, label: String?)

        fun track(stat: Stat, category: String?, label: String?, properties: Map<String, *>?)

        fun refreshMetadata(username: String?)

        fun flush()
    }
}
