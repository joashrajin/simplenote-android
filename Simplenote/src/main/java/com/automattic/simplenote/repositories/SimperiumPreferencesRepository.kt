package com.automattic.simplenote.repositories

import android.content.SharedPreferences
import android.util.Log
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.di.IoDispatcher
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.MAX_RECENT_SEARCHES
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.StrUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketObjectNameInvalid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

class SimperiumPreferencesRepository @Inject constructor(
    private val preferencesBucket: Bucket<Preferences>,
    private val sharedPreferences: SharedPreferences,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : PreferencesRepository {

    // Scoped as a singleton in DataModule: the snapshot is initialized once at construction with a
    // guarded bucket read (falling back to the pre-init default of enabled analytics on failure)
    // and kept fresh by a process-lifetime bucket listener across local saves, deletions, remote
    // sync changes, and logout resets.
    private val analyticsSnapshot = AtomicBoolean(readAnalyticsEnabledOrDefault())

    private val analyticsBucketListener = object : Bucket.Listener<Preferences> {
        override fun onSaveObject(bucket: Bucket<Preferences>?, preferences: Preferences?) {
            if (preferences?.simperiumKey == PREFERENCES_OBJECT_KEY) {
                analyticsSnapshot.set(preferences.analyticsEnabled)
            }
        }

        override fun onDeleteObject(bucket: Bucket<Preferences>?, preferences: Preferences?) {
            if (preferences?.simperiumKey == PREFERENCES_OBJECT_KEY) {
                analyticsSnapshot.set(DEFAULT_ANALYTICS_ENABLED)
            }
        }

        override fun onNetworkChange(
            bucket: Bucket<Preferences>?,
            changeType: Bucket.ChangeType?,
            key: String?,
        ) {
            when (changeType) {
                Bucket.ChangeType.RESET -> analyticsSnapshot.set(DEFAULT_ANALYTICS_ENABLED)
                Bucket.ChangeType.REMOVE -> {
                    if (key == PREFERENCES_OBJECT_KEY) {
                        analyticsSnapshot.set(DEFAULT_ANALYTICS_ENABLED)
                    }
                }
                Bucket.ChangeType.INDEX -> analyticsSnapshot.set(readAnalyticsEnabledOrDefault())
                Bucket.ChangeType.INSERT,
                Bucket.ChangeType.MODIFY -> {
                    if (key == PREFERENCES_OBJECT_KEY) {
                        analyticsSnapshot.set(readAnalyticsEnabledOrDefault())
                    }
                }
                else -> Unit
            }
        }

        override fun onBeforeUpdateObject(bucket: Bucket<Preferences>?, preferences: Preferences?) = Unit

        override fun onLocalQueueChange(bucket: Bucket<Preferences>?, queuedObjects: Set<String?>?) = Unit

        override fun onSyncObject(bucket: Bucket<Preferences>?, key: String?) = Unit
    }

    init {
        preferencesBucket.addListener(analyticsBucketListener)
    }

    override suspend fun isAnalyticsEnabled(): Boolean = withContext(ioDispatcher) {
        readAnalyticsEnabled().also(analyticsSnapshot::set)
    }

    override suspend fun setAnalyticsEnabled(enabled: Boolean) = withContext(ioDispatcher) {
        val preferences = getOrCreatePreferences() ?: return@withContext
        preferences.analyticsEnabled = enabled
        preferences.save()
        analyticsSnapshot.set(enabled)
    }

    override fun analyticsEnabledSnapshot(): Boolean = analyticsSnapshot.get()

    override suspend fun recentSearches(): List<String> = withContext(ioDispatcher) {
        getOrCreatePreferences()?.nonBlankRecentSearches() ?: emptyList()
    }

    override suspend fun addRecentSearch(query: String, index: Int) = withContext(ioDispatcher) {
        if (query.isBlank()) return@withContext
        val preferences = getOrCreatePreferences() ?: return@withContext
        val recents = preferences.nonBlankRecentSearches()
        recents.remove(query)
        recents.add(index.coerceIn(0, recents.size), query)
        preferences.setRecentSearches(recents.take(MAX_RECENT_SEARCHES))
        preferences.save()
    }

    override suspend fun removeRecentSearch(query: String): Int = withContext(ioDispatcher) {
        val preferences = getOrCreatePreferences() ?: return@withContext -1
        val recents = preferences.nonBlankRecentSearches()
        val removedIndex = recents.indexOf(query)
        recents.remove(query)
        preferences.setRecentSearches(recents)
        preferences.save()
        removedIndex
    }

    override fun preferencesChanged(): Flow<Unit> = callbackFlow {
        val onSaveListener = Bucket.OnSaveObjectListener<Preferences> { _, _ -> trySend(Unit) }
        val onDeleteListener = Bucket.OnDeleteObjectListener<Preferences> { _, _ -> trySend(Unit) }
        val onNetworkChangeListener = Bucket.OnNetworkChangeListener<Preferences> { _, _, _ -> trySend(Unit) }
        preferencesBucket.addOnSaveObjectListener(onSaveListener)
        preferencesBucket.addOnDeleteObjectListener(onDeleteListener)
        preferencesBucket.addOnNetworkChangeListener(onNetworkChangeListener)
        awaitClose {
            preferencesBucket.removeOnSaveObjectListener(onSaveListener)
            preferencesBucket.removeOnDeleteObjectListener(onDeleteListener)
            preferencesBucket.removeOnNetworkChangeListener(onNetworkChangeListener)
        }
    }.conflate().flowOn(ioDispatcher)

    override suspend fun sortOrder(): SortOrder = withContext(ioDispatcher) {
        val stored = try {
            sharedPreferences.getString(PrefUtils.PREF_SORT_ORDER, DEFAULT_SORT_ORDER)
        } catch (exception: ClassCastException) {
            DEFAULT_SORT_ORDER
        }
        SortOrder.fromPreference(StrUtils.strToInt(stored, 0))
    }

    private fun readAnalyticsEnabled(): Boolean = try {
        preferencesBucket.get(PREFERENCES_OBJECT_KEY).analyticsEnabled
    } catch (exception: BucketObjectMissingException) {
        DEFAULT_ANALYTICS_ENABLED
    }

    private fun readAnalyticsEnabledOrDefault(): Boolean = try {
        readAnalyticsEnabled()
    } catch (exception: RuntimeException) {
        Log.w(Simplenote.TAG, "Unable to read the analytics preference; defaulting to enabled", exception)
        DEFAULT_ANALYTICS_ENABLED
    }

    private fun Preferences.nonBlankRecentSearches() =
        recentSearches.filterNotTo(mutableListOf()) { it.isBlank() }

    private fun getOrCreatePreferences(): Preferences? = try {
        preferencesBucket.get(PREFERENCES_OBJECT_KEY)
    } catch (exception: BucketObjectMissingException) {
        try {
            preferencesBucket.newObject(PREFERENCES_OBJECT_KEY).also(Preferences::save)
        } catch (invalid: BucketObjectNameInvalid) {
            Log.e(Simplenote.TAG, "Could not create preferences entity", invalid)
            null
        }
    }

    companion object {
        private const val DEFAULT_ANALYTICS_ENABLED = true
        private const val DEFAULT_SORT_ORDER = "0"
    }
}
