package com.automattic.simplenote.repositories

import android.content.SharedPreferences
import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.core.content.edit
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.di.IoDispatcher
import com.automattic.simplenote.di.MainDispatcher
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * A choice made with [setAnalyticsEnabled] counts until the server has acknowledged it: until then every read gives
 * the choice kept on the device, and a preferences object that says otherwise is written again. After a download and
 * at a start, it is also saved again while only the server's version says otherwise.
 *
 * "On" is what the app starts with, so it only counts that way once the server's version of the preferences object
 * is known. Before that, a synced "off" wins over it.
 *
 * A choice that the server's version already states has nothing to wait for: it is left to ordinary sync, so that a
 * later change from another device wins.
 */
class SimperiumPreferencesRepository @Inject constructor(
    private val preferencesBucket: Bucket<Preferences>,
    private val sharedPreferences: SharedPreferences,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @MainDispatcher mainDispatcher: CoroutineDispatcher,
) : PreferencesRepository {

    // Writes that follow a bucket event leave Simperium's thread. On the main thread they can't cross a logout.
    private val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)

    // Scoped as a singleton in DataModule: the snapshot is initialized once at construction with a
    // guarded bucket read (falling back to the choice kept on the device) and kept fresh by a
    // process-lifetime bucket listener across local saves, deletions, remote sync changes, and
    // logout resets.
    private val analyticsSnapshot = AtomicBoolean(readAnalyticsEnabledOrKept())

    // The last tap, until the server sends something. The save of an earlier one can be reported after it
    @Volatile
    private var tapped: Boolean? = null

    // Simperium stores a save on its own thread. Until then a new object is only here, and a second would replace it
    @Volatile
    private var unstored: Preferences? = null

    private val analyticsBucketListener = object : Bucket.Listener<Preferences> {
        override fun onSaveObject(bucket: Bucket<Preferences>?, preferences: Preferences?) {
            if (preferences?.simperiumKey == PREFERENCES_OBJECT_KEY) {
                forgetUnstored()
                // On the main thread, so that a tap can't land in the middle
                mainScope.launch { onSaved(preferences) }
            }
        }

        override fun onDeleteObject(bucket: Bucket<Preferences>?, preferences: Preferences?) {
            if (preferences?.simperiumKey == PREFERENCES_OBJECT_KEY) {
                forgetUnstored()
                analyticsSnapshot.set(keptChoice())
            }
        }

        override fun onNetworkChange(
            bucket: Bucket<Preferences>?,
            changeType: Bucket.ChangeType?,
            key: String?,
        ) {
            when (changeType) {
                Bucket.ChangeType.RESET -> {
                    tapped = null
                    forgetUnstored()
                    analyticsSnapshot.set(keptChoice())
                }
                Bucket.ChangeType.REMOVE -> {
                    if (key == PREFERENCES_OBJECT_KEY) {
                        tapped = null
                        forgetUnstored()
                        analyticsSnapshot.set(keptChoice())
                    }
                }
                Bucket.ChangeType.INDEX -> {
                    onDownloaded()
                    sendOffToAccountWithoutObject()
                }
                Bucket.ChangeType.INSERT,
                Bucket.ChangeType.MODIFY -> {
                    if (key == PREFERENCES_OBJECT_KEY) {
                        onDownloaded()
                    }
                }
                else -> Unit
            }
        }

        override fun onBeforeUpdateObject(bucket: Bucket<Preferences>?, preferences: Preferences?) = Unit

        // A change that turns out to be empty is dropped without an answer from the server
        override fun onLocalQueueChange(bucket: Bucket<Preferences>?, queuedObjects: Set<String?>?) {
            if (queuedObjects?.contains(PREFERENCES_OBJECT_KEY) == false) {
                endWaitIfAcknowledged()
            }
        }

        // The server has accepted a change made here, or sent one
        override fun onSyncObject(bucket: Bucket<Preferences>?, key: String?) {
            if (key == PREFERENCES_OBJECT_KEY) {
                endWaitIfAcknowledged()
                waitForOnAfterAcceptedOff()
                restoreUnacknowledgedChoice()
            }
        }

        private fun onSaved(preferences: Preferences) {
            val last = tapped
            // The save of an earlier tap, reported late. With a choice waiting, restoreUnacknowledgedChoice sees to it
            if (last != null && !isUnacknowledged() && preferences.analyticsEnabled != last) {
                setAnalyticsEnabled(last)
                return
            }
            analyticsSnapshot.set(choiceIn(preferences))
            keep(preferences)
            restoreUnacknowledgedChoice()
        }

        private fun onDownloaded() {
            tapped = null
            refreshSnapshot()
            endWaitIfAcknowledged()
            restoreUnacknowledgedChoice(isAfterDownload = true)
        }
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
        // The process may have ended between an event and what follows it
        endWaitIfAcknowledged()
        restoreUnacknowledgedChoice(isAfterDownload = true)
    }

    override suspend fun isAnalyticsEnabled(): Boolean = withContext(ioDispatcher) {
        readAnalyticsEnabled().also(analyticsSnapshot::set)
    }

    override fun setAnalyticsEnabled(enabled: Boolean) {
        val stored = storedPreferences()
        if (enabled && (stored == null || stored.isNew)) {
            turnOnWithoutServerVersion(stored)
            return
        }
        val preferences = stored ?: getOrCreatePreferences() ?: return
        // No choice reads as "on"
        val serverHasIt = !preferences.isNew && (preferences.serverAnalyticsChoice ?: true) == enabled
        sharedPreferences.edit {
            putBoolean(PrefUtils.PREF_ANALYTICS, enabled)
            if (serverHasIt) {
                remove(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED)
            } else {
                putBoolean(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED, true)
            }
        }
        tapped = enabled
        // Where the server states no choice, "on" stays unsaid, or it would overwrite a later "off" from elsewhere
        if (enabled && preferences.serverAnalyticsChoice == null) {
            preferences.clearAnalyticsChoice()
        } else {
            preferences.analyticsEnabled = enabled
        }
        preferences.save()
        // Set here: Simperium reports no save for a value that is back to what the server last acknowledged
        analyticsSnapshot.set(enabled)
    }

    // Stores no "on" that a download would have to lose against, and takes back an unsent "off"
    private fun turnOnWithoutServerVersion(stored: Preferences?) {
        val tookBackOff = isUnacknowledged()
        tapped = null
        sharedPreferences.edit {
            putBoolean(PrefUtils.PREF_ANALYTICS, true)
            remove(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED)
        }
        // After a tap on "off" its save may still be waiting to run, so another has to follow it
        if (tookBackOff || stored?.lacksAnalyticsChoice == false) {
            (stored ?: getOrCreatePreferences())?.run {
                clearAnalyticsChoice()
                save()
            }
        }
        analyticsSnapshot.set(true)
    }

    override fun openAnalyticsChoice(): Boolean {
        val preferences = storedPreferences()
        val choice = when {
            // Only "off" is written, here and below: "on" reads the same unsaid, and saying it could overwrite
            // a synced "off" that has not been downloaded yet
            preferences == null -> keptChoice().also { kept ->
                if (!kept) getOrCreatePreferences()?.save()
            }
            preferences.lacksAnalyticsChoice -> keptChoice().also { kept ->
                if (!kept) {
                    preferences.analyticsEnabled = false
                    preferences.save()
                }
            }
            else -> choiceIn(preferences).also { keep(preferences) }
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

    // An object the server has no version of states only what was chosen here, which the kept value has too
    private fun choiceIn(preferences: Preferences): Boolean =
        if (isUnacknowledged() || preferences.isNew || preferences.lacksAnalyticsChoice) {
            keptChoice()
        } else {
            preferences.analyticsEnabled
        }

    private fun isUnacknowledged(): Boolean =
        sharedPreferences.getBoolean(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED, false)

    private fun endWaitIfAcknowledged() {
        if (!isUnacknowledged()) return
        try {
            val preferences = storedPreferences() ?: return
            val kept = keptChoice()
            // The stored object too: a save that has not run yet can still change it
            val isStored = !preferences.lacksAnalyticsChoice && preferences.analyticsEnabled == kept
            if (isStored && preferences.serverAnalyticsChoice == kept) {
                sharedPreferences.edit { remove(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED) }
            }
        } catch (exception: RuntimeException) {
            Log.w(Simplenote.TAG, "Unable to read the analytics preference", exception)
        }
    }

    // "On" was left unsaid while the server had not answered an "off". Now that it has accepted that, taking the choice
    // away again would leave a device that got the "off" with it. Read at once: the next change is sent after this
    private fun waitForOnAfterAcceptedOff() {
        if (isUnacknowledged() || !keptChoice()) return
        try {
            val preferences = storedPreferences() ?: return
            if (preferences.lacksAnalyticsChoice && preferences.serverAnalyticsChoice == false) {
                sharedPreferences.edit { putBoolean(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED, true) }
            }
        } catch (exception: RuntimeException) {
            Log.w(Simplenote.TAG, "Unable to read the analytics preference", exception)
        }
    }

    // Not after a save or a change of the queue: the server's version stays behind until it answers, or if it refuses
    private fun restoreUnacknowledgedChoice(isAfterDownload: Boolean = false) {
        if (!isUnacknowledged()) return
        mainScope.launch {
            try {
                // Read before the object: once there is a change version, the download has stored the row too
                val isDownloaded = isAfterDownload && preferencesBucket.hasChangeVersion()
                val preferences = storedPreferences() ?: return@launch
                if (!isUnacknowledged()) return@launch
                val kept = keptChoice()
                // The row can have the choice with nothing queued that would send it
                val isUnsent = isDownloaded && preferences.serverAnalyticsChoice != kept
                if (preferences.lacksAnalyticsChoice || preferences.analyticsEnabled != kept || isUnsent) {
                    preferences.analyticsEnabled = kept
                    preferences.save()
                }
            } catch (exception: RuntimeException) {
                Log.w(Simplenote.TAG, "Unable to write the analytics choice", exception)
            }
        }
    }

    // For a choice made while logged out: an account without a preferences object has nothing to write it into
    private fun sendOffToAccountWithoutObject() {
        mainScope.launch {
            try {
                if (isUnacknowledged() && !keptChoice() && storedPreferences() == null) {
                    getOrCreatePreferences()?.save()
                }
            } catch (exception: RuntimeException) {
                Log.w(Simplenote.TAG, "Unable to write the analytics choice", exception)
            }
        }
    }

    // What the synced object says is remembered, so that losing the object does not bring back an older choice
    private fun keep(preferences: Preferences) {
        if (isUnacknowledged() || preferences.isNew || preferences.lacksAnalyticsChoice) return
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
    } catch (full: SQLiteException) {
        Log.e(Simplenote.TAG, "Could not create preferences entity", full)
        null
    }

    // The caller saves. Saving here too would be two saves of one new object, and the second could be lost
    @Synchronized
    private fun getOrCreatePreferences(): Preferences? = storedPreferences()?.also { unstored = null }
        ?: unstored
        ?: newPreferences()?.also { created ->
            // "On" is left unsaid: it reads the same, and saying it could overwrite a synced "off"
            // that has not been downloaded yet
            if (!keptChoice()) created.analyticsEnabled = false
            unstored = created
        }

    // Without the lock: a logout, which resets the bucket, would wait for a thread that has it and waits for the logout
    private fun forgetUnstored() {
        unstored = null
    }

    companion object {
        private const val DEFAULT_SORT_ORDER = "0"
    }
}
