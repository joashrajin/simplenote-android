package com.automattic.simplenote

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.automattic.simplenote.di.DefaultDispatcher
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils
import com.simperium.client.Bucket
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Application-scoped coordinator that translates note mutations and widget-affecting preference
 * changes into coalesced home-screen widget broadcasts.
 */
@Singleton
class WidgetRefreshCoordinator internal constructor(
    private val context: Context,
    private val notesRepository: NotesRepository,
    private val dispatcher: CoroutineDispatcher,
    private val debounceMs: Long,
    private val onDispatch: (changedNoteKeys: Set<String>?, isDataOnly: Boolean) -> Unit,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        notesRepository: NotesRepository,
        @DefaultDispatcher dispatcher: CoroutineDispatcher,
    ) : this(
        context = context,
        notesRepository = notesRepository,
        dispatcher = dispatcher,
        debounceMs = DEFAULT_DEBOUNCE_MS,
        onDispatch = { changedNoteKeys, isDataOnly ->
            WidgetUtils.updateNoteWidgets(context, changedNoteKeys, isDataOnly)
        },
    )

    private val lock = Any()
    private val pendingKeys = LinkedHashSet<String>()
    private var pendingWildcard = false
    private var hasPendingMutation = false
    private var scope: CoroutineScope? = null
    private var debounceJob: Job? = null
    private var preferences: SharedPreferences? = null

    private val preferenceChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && key in WILDCARD_PREFERENCE_KEYS) {
            flushImmediateWildcard()
        }
    }

    fun start() {
        val activeScope = synchronized(lock) {
            if (scope != null) {
                return
            }
            CoroutineScope(SupervisorJob() + dispatcher).also { scope = it }
        }

        val defaultPrefs = PreferenceManager.getDefaultSharedPreferences(context)
        synchronized(lock) {
            if (scope !== activeScope) {
                return
            }
            preferences = defaultPrefs
            defaultPrefs.registerOnSharedPreferenceChangeListener(preferenceChangeListener)
        }

        activeScope.launch {
            notesRepository.noteChanges().collect { change ->
                onNoteChange(change)
            }
        }
    }

    fun stop() {
        val scopeToCancel: CoroutineScope?
        val prefsToUnregister: SharedPreferences?
        synchronized(lock) {
            scopeToCancel = scope
            scope = null
            debounceJob?.cancel()
            debounceJob = null
            pendingKeys.clear()
            pendingWildcard = false
            hasPendingMutation = false
            prefsToUnregister = preferences
            preferences = null
        }
        prefsToUnregister?.unregisterOnSharedPreferenceChangeListener(preferenceChangeListener)
        scopeToCancel?.cancel()
    }

    fun flushImmediateWildcard() {
        synchronized(lock) {
            debounceJob?.cancel()
            debounceJob = null
            pendingKeys.clear()
            pendingWildcard = false
            hasPendingMutation = false
        }
        onDispatch(null, false)
    }

    private fun onNoteChange(change: NoteChange) {
        when (change) {
            is NoteChange.Saved -> scheduleKeyedRefresh(change.key)
            is NoteChange.Deleted -> scheduleKeyedRefresh(change.key)
            is NoteChange.NetworkChanged -> {
                if (change.type == Bucket.ChangeType.INDEX || change.key.isNullOrEmpty()) {
                    scheduleWildcardRefresh()
                } else {
                    scheduleKeyedRefresh(change.key)
                }
            }
        }
    }

    private fun scheduleKeyedRefresh(key: String) {
        synchronized(lock) {
            hasPendingMutation = true
            if (!pendingWildcard) {
                pendingKeys.add(key)
            }
            rescheduleDebounceLocked()
        }
    }

    private fun scheduleWildcardRefresh() {
        synchronized(lock) {
            hasPendingMutation = true
            pendingWildcard = true
            pendingKeys.clear()
            rescheduleDebounceLocked()
        }
    }

    private fun rescheduleDebounceLocked() {
        val activeScope = scope ?: return
        debounceJob?.cancel()
        debounceJob = activeScope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            flushPending()
        }
    }

    private fun flushPending() {
        val isWildcard: Boolean
        val keysSnapshot: Set<String>?
        synchronized(lock) {
            if (!hasPendingMutation) {
                return
            }
            isWildcard = pendingWildcard
            keysSnapshot = if (isWildcard) null else pendingKeys.toSet()
            pendingKeys.clear()
            pendingWildcard = false
            hasPendingMutation = false
            debounceJob = null
        }
        onDispatch(keysSnapshot, !isWildcard)
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 1_500L

        internal val WILDCARD_PREFERENCE_KEYS = setOf(
            PrefUtils.PREF_SORT_ORDER,
            PrefUtils.PREF_CONDENSED_LIST,
            PrefUtils.PREF_THEME,
            PrefUtils.PREF_STYLE_INDEX,
        )
    }
}
