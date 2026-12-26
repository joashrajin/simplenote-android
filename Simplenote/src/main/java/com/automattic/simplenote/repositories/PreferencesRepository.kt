package com.automattic.simplenote.repositories

import com.automattic.simplenote.search.SortOrder
import kotlinx.coroutines.flow.Flow

interface PreferencesRepository {
    /**
     * The synced choice. While the Simperium preferences object is missing or holds none, the choice kept on the
     * device, which is on if the user never chose.
     */
    suspend fun isAnalyticsEnabled(): Boolean

    /** Stored before this returns, so a screen that closes right after cannot lose it. */
    fun setAnalyticsEnabled(enabled: Boolean)

    /** For Settings as it opens: makes a missing synced object, and returns the choice that counts. */
    fun openAnalyticsChoice(): Boolean

    /**
     * Lock-free cached read for synchronous callers such as the static [com.automattic.simplenote.Simplenote.analyticsIsEnabled]
     * bridge. Initialized from the bucket at singleton construction and kept fresh by a process-lifetime bucket
     * listener as well as [isAnalyticsEnabled] and [setAnalyticsEnabled].
     */
    fun analyticsEnabledSnapshot(): Boolean

    suspend fun recentSearches(): List<String>

    suspend fun addRecentSearch(query: String, index: Int = 0)

    /**
     * Drops [query] from the recent searches and returns the index it occupied (-1 when it was
     * not stored) — the index the legacy NoteListFragment.deleteSearchItem captured for the
     * undo bar to restore through [addRecentSearch].
     */
    suspend fun removeRecentSearch(query: String): Int

    fun preferencesChanged(): Flow<Unit>

    suspend fun sortOrder(): SortOrder
}
