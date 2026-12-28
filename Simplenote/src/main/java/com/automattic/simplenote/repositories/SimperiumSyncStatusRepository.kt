package com.automattic.simplenote.repositories

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import androidx.preference.PreferenceManager
import com.automattic.simplenote.SyncTimes
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.unsavedKeys
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.android.AndroidClient
import com.simperium.android.AsyncAuthClient.USER_ACCESS_TOKEN_PREFERENCE
import com.simperium.client.Bucket
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SimperiumSyncStatusRepository internal constructor(
    private val noteSyncTimes: SyncTimes<Note>,
    initialNetworkAvailable: Boolean,
    registerNetworkCallback: ((onAvailabilityChanged: (Boolean) -> Unit) -> Unit)?,
    private val scope: CoroutineScope,
    private val debounceMillis: Long = DEBOUNCE_MILLIS,
    initialHasAccount: Boolean = true,
    private val clockMillis: () -> Long = SystemClock::elapsedRealtime,
    private val unsavedNoteKeys: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
) : SyncStatusRepository {

    private var unregisterNetworkCallback: (() -> Unit)? = null
    private var unregisterAccountListener: (() -> Unit)? = null

    @Inject
    constructor(
        @ApplicationContext context: Context,
        noteSyncTimes: SyncTimes<Note>,
        notesBucket: Bucket<Note>,
    ) : this(
        context = context,
        noteSyncTimes = noteSyncTimes,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        unsavedNoteKeys = notesBucket.unsavedKeys,
    )

    internal constructor(
        context: Context,
        noteSyncTimes: SyncTimes<Note>,
        scope: CoroutineScope,
        unsavedNoteKeys: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    ) : this(
        noteSyncTimes = noteSyncTimes,
        initialNetworkAvailable = NetworkUtils.isNetworkAvailable(context),
        registerNetworkCallback = null,
        scope = scope,
        debounceMillis = DEBOUNCE_MILLIS,
        initialHasAccount = hasAccount(context),
        clockMillis = SystemClock::elapsedRealtime,
        unsavedNoteKeys = unsavedNoteKeys,
    ) {
        unregisterNetworkCallback = registerSystemNetworkCallback(context) { available ->
            onSystemNetworkAvailabilityChanged(available)
        }
        unregisterAccountListener = registerAccountListener(context) { hasAccount.value = it }
    }

    private val isNetworkConnected = MutableStateFlow(initialNetworkAvailable)
    private val unsyncedNoteKeys = MutableStateFlow(noteSyncTimes.getUnsyncedKeys())
    private val syncTimeRevision = MutableStateFlow(0L)
    private val hasAccount = MutableStateFlow(initialHasAccount)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val debouncedOnlineState: StateFlow<Boolean> = run {
        val isFirstEmission = AtomicBoolean(true)
        isNetworkConnected
            .transformLatest { online ->
                if (isFirstEmission.compareAndSet(true, false)) {
                    emit(online)
                } else {
                    if (debounceMillis > 0L) {
                        delay(debounceMillis)
                    }
                    emit(online)
                }
            }
            .distinctUntilChanged()
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = initialNetworkAvailable,
            )
    }

    /**
     * True once [isPending] has held for [SYNCING_DELAY_MILLIS]. Most saves reach the server sooner, and showing them
     * would move the list down and back up.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun isSlowToSync(isPending: (Set<String>) -> Boolean): Flow<Boolean> = unsyncedNoteKeys
        .map(isPending)
        .distinctUntilChanged()
        .transformLatest { pending ->
            if (pending) delay(SYNCING_DELAY_MILLIS)
            emit(pending)
        }
        .onStart { emit(false) }
        .distinctUntilChanged()

    /** The keys that have each been unsynced for [SYNCING_DELAY_MILLIS] without a break. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val slowNoteKeys: Flow<Set<String>> = channelFlow {
        // Insertion-ordered by first-seen time; with a monotonic clock, deadlines are non-decreasing.
        val pendingDeadlines = LinkedHashMap<String, Long>()
        val slowKeys = LinkedHashSet<String>()
        var dirty = true

        unsyncedNoteKeys.collectLatest { keys ->
            pendingDeadlines.keys.retainAll(keys)
            if (slowKeys.retainAll(keys)) {
                dirty = true
            }

            var now = clockMillis()
            for (key in keys) {
                if (key !in slowKeys && key !in pendingDeadlines) {
                    pendingDeadlines[key] = now + SYNCING_DELAY_MILLIS
                }
            }

            while (true) {
                val iterator = pendingDeadlines.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.value <= now) {
                        if (slowKeys.add(entry.key)) {
                            dirty = true
                        }
                        iterator.remove()
                    } else {
                        break
                    }
                }

                if (dirty) {
                    send(slowKeys.toSet())
                    dirty = false
                }

                val nextDeadline = pendingDeadlines.values.firstOrNull() ?: break
                val remaining = nextDeadline - now
                if (remaining > 0L) {
                    delay(remaining)
                }
                now = maxOf(clockMillis(), nextDeadline)
            }
        }
    }

    override val syncState: StateFlow<SyncStatusState> = combine(
        debouncedOnlineState,
        unsyncedNoteKeys,
        isSlowToSync { it.isNotEmpty() },
        slowNoteKeys,
        hasAccount,
    ) { isOnline, unsyncedKeys, isSlow, slowKeys, hasAccount ->
        if (!hasAccount) return@combine SyncStatusState(isSyncExpected = false)

        val connectionState = when {
            !isOnline -> SyncConnectionState.OFFLINE
            isSlow && unsyncedKeys.isNotEmpty() -> SyncConnectionState.SYNCING
            else -> SyncConnectionState.ONLINE
        }
        SyncStatusState(
            connectionState = connectionState,
            isOnline = isOnline,
            unsyncedNoteKeys = unsyncedKeys,
            markedNoteKeys = if (isOnline) unsyncedKeys intersect slowKeys else unsyncedKeys,
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = if (initialHasAccount) {
            buildInitialState(initialNetworkAvailable, noteSyncTimes.getUnsyncedKeys())
        } else {
            SyncStatusState(isSyncExpected = false)
        },
    )

    private val syncTimeListener = object : SyncTimes.SyncTimeListener {
        override fun onRemove(entityId: String?) = readSyncTimes()

        override fun onUpdate(entityId: String?, lastSyncTime: Calendar?, isSynced: Boolean) = readSyncTimes()

        override fun onLoaded() = readSyncTimes()

        override fun onQueueUpdate(changedEntityIds: Set<String?>, syncTimes: SyncTimes<*>) = readSyncTimes()
    }

    internal val syncTimeReadCount: Long
        get() = syncTimeRevision.value

    // More than one Simperium thread reports, so each reads and writes in one step: an older set must not land last.
    @Synchronized
    private fun readSyncTimes() {
        unsyncedNoteKeys.value = noteSyncTimes.getUnsyncedKeys()
        syncTimeRevision.value += 1L
    }

    init {
        noteSyncTimes.addListener(syncTimeListener)
        registerNetworkCallback?.invoke { available ->
            onSystemNetworkAvailabilityChanged(available)
        }
    }

    private fun onSystemNetworkAvailabilityChanged(available: Boolean) {
        isNetworkConnected.value = available
    }

    internal fun close() {
        noteSyncTimes.removeListener(syncTimeListener)
        unregisterNetworkCallback?.invoke()
        unregisterNetworkCallback = null
        unregisterAccountListener?.invoke()
        unregisterAccountListener = null
        scope.cancel()
    }

    override fun observeNoteSyncState(noteKey: String): Flow<NoteSyncState> = combine(
        debouncedOnlineState,
        unsyncedNoteKeys,
        syncTimeRevision,
        isSlowToSync { noteKey in it },
        hasAccount,
    ) { isOnline, _, _, isSlow, hasAccount ->
        val isSynced = !hasAccount || noteSyncTimes.isSynced(noteKey)
        NoteSyncState(
            noteKey = noteKey,
            isSynced = isSynced,
            lastSyncTime = noteSyncTimes.getLastSyncTime(noteKey),
            isOnline = isOnline || !hasAccount,
            isSyncing = isSlow && !isSynced,
            isSyncExpected = hasAccount,
        )
    }.combine(unsavedNoteKeys) { state, unsaved ->
        if (noteKey in unsaved) state.copy(isSynced = false, isSyncing = false, isNotSaved = true) else state
    }.distinctUntilChanged()

    override fun isNoteSynced(noteKey: String?): Boolean =
        noteKey !in unsavedNoteKeys.value && (!hasAccount.value || noteSyncTimes.isSynced(noteKey))

    companion object {
        const val DEBOUNCE_MILLIS = 2_000L
        const val SYNCING_DELAY_MILLIS = 1_500L

        // A login, even a rejected one, or one that is required: either way the notes are waiting for it.
        private fun hasAccount(context: Context): Boolean =
            !AndroidClient.sharedPreferences(context).getString(USER_ACCESS_TOKEN_PREFERENCE, null).isNullOrEmpty() ||
                PreferenceManager.getDefaultSharedPreferences(context)
                    .getBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)

        // Signing in and out write the stored login, so the status follows without a restart.
        private fun registerAccountListener(context: Context, onChanged: (Boolean) -> Unit): () -> Unit {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                onChanged(hasAccount(context))
            }
            val preferences = listOf(
                AndroidClient.sharedPreferences(context),
                PreferenceManager.getDefaultSharedPreferences(context),
            )
            preferences.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
            onChanged(hasAccount(context))
            return { preferences.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) } }
        }

        private fun buildInitialState(
            initialNetworkAvailable: Boolean,
            initialUnsyncedKeys: Set<String>,
        ): SyncStatusState {
            val connectionState = when {
                !initialNetworkAvailable -> SyncConnectionState.OFFLINE
                else -> SyncConnectionState.ONLINE
            }
            return SyncStatusState(
                connectionState = connectionState,
                isOnline = initialNetworkAvailable,
                unsyncedNoteKeys = initialUnsyncedKeys,
                markedNoteKeys = if (initialNetworkAvailable) emptySet() else initialUnsyncedKeys,
            )
        }

        private fun registerSystemNetworkCallback(
            context: Context,
            onAvailabilityChanged: (Boolean) -> Unit,
        ): (() -> Unit)? {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val capabilities = cm.getNetworkCapabilities(network)
                    val hasInternet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        ?: NetworkUtils.isNetworkAvailable(context)
                    onAvailabilityChanged(hasInternet)
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) {
                    onAvailabilityChanged(
                        networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    )
                }

                // The default network callback, from API 24, reports a replacement as available, so a loss leaves
                // none. The system may still name the lost one as active here.
                override fun onLost(network: Network) {
                    onAvailabilityChanged(
                        Build.VERSION.SDK_INT < Build.VERSION_CODES.N && NetworkUtils.isNetworkAvailable(context)
                    )
                }
            }

            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    cm.registerDefaultNetworkCallback(callback)
                } else {
                    val request = NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build()
                    cm.registerNetworkCallback(request, callback)
                }
                {
                    try {
                        cm.unregisterNetworkCallback(callback)
                    } catch (_: RuntimeException) {
                        // Ignore if already unregistered or unavailable in test environments.
                    }
                }
            } catch (_: RuntimeException) {
                // Ignore in restricted or test environments where network callbacks are unavailable.
                null
            }
        }
    }
}
