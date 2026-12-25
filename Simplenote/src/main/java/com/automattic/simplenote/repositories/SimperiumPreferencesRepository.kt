package com.automattic.simplenote.repositories

import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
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
    // guarded bucket read (falling back to the choice kept on the device) and kept fresh by a
    // process-lifetime bucket listener across local saves, deletions, remote sync changes, and
    // logout resets.
    private val analyticsSnapshot = AtomicBoolean(readAnalyticsEnabledOrKept())

    private val analyticsBucketListener = object : Bucket.Listener<Preferences> {
        override fun onSaveObject(bucket: Bucket<Preferences>?, preferences: Preferences?) {
            if (preferences?.simperiumKey == PREFERENCES_OBJECT_KEY) {
                analyticsSnapshot.set(choiceIn(preferences))
                keep(preferences)
            }
        }

        override fun onDeleteObject(bucket: Bucket<Preferences>?, preferences: Preferences?) {
            if (preferences?.simperiumKey == PREFERENCES_OBJECT_KEY) {
                analyticsSnapshot.set(keptChoice())
            }
        }

        override fun onNetworkChange(
            bucket: Bucket<Preferences>?,
            changeType: Bucket.ChangeType?,
            key: String?,
        ) {
            when (changeType) {
                Bucket.ChangeType.RESET -> analyticsSnapshot.set(keptChoice())
                Bucket.ChangeType.REMOVE -> {
                    if (key == PREFERENCES_OBJECT_KEY) {
                        analyticsSnapshot.set(keptChoice())
                    }
                }
                Bucket.ChangeType.INDEX -> refreshSnapshot()
                Bucket.ChangeType.INSERT,
                Bucket.ChangeType.MODIFY -> {
                    if (key == PREFERENCES_OBJECT_KEY) {
                        refreshSnapshot()
                    }
                }
                else -> Unit
            }
        }

        override fun onBeforeUpdateObject(bucket: Bucket<Preferences>?, preferences: Preferences?) = Unit

        override fun onLocalQueueChange(bucket: Bucket<Preferences>?, queuedObjects: Set<String?>?) = Unit

        override fun onSyncObject(bucket: Bucket<Preferences>?, key: String?) = Unit
    }

    // Settings can change the kept choice with no synced object to save, so no bucket event follows. A field,
    // because SharedPreferences holds its listeners weakly.
    private val keptChoiceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PrefUtils.PREF_ANALYTICS) {
            // The object, if there is one, still wins
            try {
                analyticsSnapshot.set(choiceIn(preferencesBucket.get(PREFERENCES_OBJECT_KEY)))
            } catch (e: BucketObjectMissingException) {
                analyticsSnapshot.set(keptChoice())
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    init {
        preferencesBucket.addListener(analyticsBucketListener)
        sharedPreferences.registerOnSharedPreferenceChangeListener(keptChoiceListener)
    }

    override suspend fun isAnalyticsEnabled(): Boolean = withContext(ioDispatcher) {
        readAnalyticsEnabled().also(analyticsSnapshot::set)
    }

    override fun setAnalyticsEnabled(enabled: Boolean) {
        val preferences = getOrCreatePreferences() ?: return
        preferences.analyticsEnabled = enabled
        preferences.save()
        keep(preferences)
        // Set here: Simperium reports no save for a value that is back to what the server last acknowledged
        analyticsSnapshot.set(enabled)
    }

    override fun openAnalyticsChoice(): Boolean {
        val preferences = storedPreferences()
        val choice = when {
            preferences == null -> keptChoice().also { kept ->
                newPreferences()?.run {
                    analyticsEnabled = kept
                    save()
                }
            }
            // Only "off" is written: "on" reads the same unsaid
            preferences.lacksAnalyticsChoice -> keptChoice().also { kept ->
                if (!kept) {
                    preferences.analyticsEnabled = false
                    preferences.save()
                }
            }
            else -> preferences.analyticsEnabled.also { keep(preferences) }
        }
        analyticsSnapshot.set(choice)
        return choice
    }

    override fun analyticsEnabledSnapshot(): Boolean = analyticsSnapshot.get()

    override suspend fun recentSearches(): List<String> = withContext(ioDispatcher) {
        storedPreferences()?.nonBlankRecentSearches() ?: emptyList()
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
        val preferences = storedPreferences() ?: return@withContext -1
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
        choiceIn(preferencesBucket.get(PREFERENCES_OBJECT_KEY).also(::keep))
    } catch (exception: BucketObjectMissingException) {
        keptChoice()
    }

    private fun readAnalyticsEnabledOrKept(): Boolean = try {
        readAnalyticsEnabled()
    } catch (exception: RuntimeException) {
        Log.w(Simplenote.TAG, "Unable to read the analytics preference; using the kept choice", exception)
        keptChoice()
    }

    // A failed read keeps what was last known
    private fun refreshSnapshot() {
        try {
            analyticsSnapshot.set(readAnalyticsEnabled())
        } catch (exception: RuntimeException) {
            Log.w(Simplenote.TAG, "Unable to read the analytics preference", exception)
        }
    }

    private fun keptChoice(): Boolean = PrefUtils.keptAnalyticsChoice(sharedPreferences)

    private fun choiceIn(preferences: Preferences): Boolean =
        if (preferences.lacksAnalyticsChoice) keptChoice() else preferences.analyticsEnabled

    // What the synced object says is remembered, so that losing the object does not bring back an older choice
    private fun keep(preferences: Preferences) {
        if (preferences.lacksAnalyticsChoice) return
        val choice = preferences.analyticsEnabled
        if (choice != keptChoice()) {
            sharedPreferences.edit { putBoolean(PrefUtils.PREF_ANALYTICS, choice) }
        }
    }

    private fun Preferences.nonBlankRecentSearches() =
        recentSearches.filterNotTo(mutableListOf()) { it.isBlank() }

    private fun storedPreferences(): Preferences? = try {
        preferencesBucket.get(PREFERENCES_OBJECT_KEY)
    } catch (exception: BucketObjectMissingException) {
        null
    }

    private fun newPreferences(): Preferences? = try {
        preferencesBucket.newObject(PREFERENCES_OBJECT_KEY)
    } catch (invalid: BucketObjectNameInvalid) {
        Log.e(Simplenote.TAG, "Could not create preferences entity", invalid)
        null
    }

    // The caller saves. Saving here too would be two saves of one new object, and the second could be lost
    private fun getOrCreatePreferences(): Preferences? = storedPreferences()
        ?: newPreferences()?.also { created ->
            // "On" is left unsaid: it reads the same, and saying it could overwrite a synced "off"
            // that has not been downloaded yet
            if (!keptChoice()) created.analyticsEnabled = false
        }

    companion object {
        private const val DEFAULT_SORT_ORDER = "0"
    }
}
