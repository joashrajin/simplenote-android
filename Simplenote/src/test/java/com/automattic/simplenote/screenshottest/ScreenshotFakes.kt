package com.automattic.simplenote.screenshottest

import com.automattic.simplenote.SyncTimes
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.AccountRepository
import com.automattic.simplenote.repositories.AccountStatus
import com.automattic.simplenote.repositories.CollaboratorsActionResult
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.MagicLinkRepository
import com.automattic.simplenote.repositories.MagicLinkResponseResult
import com.automattic.simplenote.repositories.NoteChange
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.repositories.NoteSyncState
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.RevisionsResult
import com.automattic.simplenote.repositories.SyncConnectionState
import com.automattic.simplenote.repositories.SyncStatusRepository
import com.automattic.simplenote.repositories.SyncStatusState
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.repositories.UserSession
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.search.SortOrder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.json.JSONObject
import org.mockito.kotlin.mock
import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Deterministic in-memory repositories backing the screenshot surfaces. They replace the
 * Simperium-bucket implementations so screenshot tests never touch buckets, the network, or the
 * real [com.automattic.simplenote.Simplenote] application class.
 */
class ScreenshotTagsRepository : TagsRepository {
    override fun saveTag(tagName: String): Boolean = true
    override suspend fun saveTagAsync(tagName: String): Boolean = true
    override fun isTagValid(tagName: String): Boolean = true
    override suspend fun isTagMissing(tagName: String): Boolean = false
    override suspend fun isTagConflict(tagName: String, oldTagName: String): Boolean = false
    override suspend fun getCanonicalTagName(tagName: String): String = tagName
    override suspend fun renameTag(tagName: String, oldTag: Tag): Boolean = true
    override suspend fun allTags(): List<TagItem> = ScreenshotHarness.SAMPLE_TAG_ITEMS
    override suspend fun searchTags(query: String): List<TagItem> =
        ScreenshotHarness.SAMPLE_TAG_ITEMS.filter { it.tag.name.contains(query, ignoreCase = true) }

    override fun navigationTags(sortAlphabetically: Boolean): Flow<List<Tag>> {
        val tags = ScreenshotHarness.SAMPLE_TAG_ITEMS.map { item -> item.tag }
        return flowOf(if (sortAlphabetically) tags.sortedBy { tag -> tag.name.lowercase() } else tags)
    }
    override suspend fun suggestTags(query: String): List<String> =
        ScreenshotHarness.SAMPLE_TAG_ITEMS.map { it.tag.name }

    override suspend fun deleteTag(tag: Tag) = Unit
    override suspend fun isTagOnNotes(tag: Tag): Boolean = false
    override suspend fun tagsChanged(): Flow<Boolean> = emptyFlow()
}

class ScreenshotCollaboratorsRepository : CollaboratorsRepository {
    override fun isValidCollaborator(collaborator: String): Boolean = false
    override suspend fun getCollaborators(noteId: String, query: String?): CollaboratorsActionResult =
        CollaboratorsActionResult.CollaboratorsList(
            collaboratorsFor(noteId).filter { it.contains(query ?: "", ignoreCase = true) }
        )

    override suspend fun addCollaborator(noteId: String, collaborator: String): CollaboratorsActionResult =
        CollaboratorsActionResult.CollaboratorsList(collaboratorsFor(noteId))

    override suspend fun removeCollaborator(noteId: String, collaborator: String): CollaboratorsActionResult =
        CollaboratorsActionResult.CollaboratorsList(collaboratorsFor(noteId) - collaborator)

    override suspend fun collaboratorsChanged(noteId: String): Flow<Boolean> = emptyFlow()

    private fun collaboratorsFor(noteId: String): List<String> = when (noteId) {
        NOTE_WITH_COLLABORATORS -> ScreenshotHarness.SAMPLE_COLLABORATORS
        // A remote client can sync exact duplicate tag emails; the repository does not dedupe.
        NOTE_WITH_DUPLICATE_COLLABORATORS -> listOf("ada@example.com", "ada@example.com")
        else -> emptyList()
    }

    companion object {
        /** Note ids the CollaboratorsActivity goldens launch with. */
        const val NOTE_WITH_COLLABORATORS = "screenshot-note-collaborators"
        const val NOTE_EMPTY = "screenshot-note-empty"

        /** Note id for the duplicate-email regression test (no golden). */
        const val NOTE_WITH_DUPLICATE_COLLABORATORS = "screenshot-note-duplicate-collaborators"
    }
}

class ScreenshotNotesRepository : NotesRepository {
    // An empty note list; the caller owns and closes the cursor, so each search returns a fresh one.
    override suspend fun search(request: NoteSearchRequest): NoteQueryResult =
        NoteQueryResult.Notes(mock(), searchSnapshot = null)

    override suspend fun getNote(key: String): Note? = null
    override suspend fun trashedNoteCount(): Int = 0
    override suspend fun interlinkSuggestions(
        titleFilter: String,
        sort: SortOrder,
        excludeNoteKey: String?,
    ): NoteQueryResult =
        NoteQueryResult.InvalidQuery

    override suspend fun referencesTo(key: String): List<NoteReference> = emptyList()
    override suspend fun hasUnsyncedNotes(): Boolean = false
    override suspend fun allNotesForExport(): List<Note> = emptyList()
    override suspend fun createNote(content: String, key: String?): Note = Note(key ?: "screenshot-note")
    override suspend fun saveNote(note: Note) = Unit
    override fun noteForImport(content: String): Note = Note("screenshot-import")
    override fun noteForImport(exportedJson: JSONObject): Note = Note("screenshot-import")
    override fun saveImportedNote(note: Note) = Unit
    override suspend fun setTrashed(keys: List<String>, trashed: Boolean) = emptyList<Note>()
    override suspend fun emptyTrash() = Unit
    override suspend fun setPinned(keys: List<String>, pinned: Boolean) = emptyList<Note>()
    override suspend fun permanentlyDelete(key: String) = Unit
    override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? = null
    override suspend fun setPublished(key: String, published: Boolean): Note? = null
    override suspend fun getRevisions(key: String, max: Int): RevisionsResult = RevisionsResult.Failure
    override fun noteChanges(): Flow<NoteChange> = emptyFlow()
}

class ScreenshotPreferencesRepository : PreferencesRepository {
    override suspend fun isAnalyticsEnabled(): Boolean = false
    override fun setAnalyticsEnabled(enabled: Boolean) = Unit
    override fun openAnalyticsChoice(): Boolean = true
    override fun analyticsEnabledSnapshot(): Boolean = false
    override suspend fun recentSearches(): List<String> = emptyList()
    override suspend fun addRecentSearch(query: String, index: Int) = Unit
    override suspend fun removeRecentSearch(query: String): Int = -1
    override fun preferencesChanged(): Flow<Unit> = emptyFlow()
    override suspend fun sortOrder(): SortOrder = SortOrder.MODIFIED_DESC
}

class ScreenshotMagicLinkRepository : MagicLinkRepository {
    override suspend fun completeLogin(username: String, authCode: String): MagicLinkResponseResult {
        completedLogins += username to authCode
        return MagicLinkResponseResult.MagicLinkError(code = 0)
    }

    override suspend fun requestLogin(username: String): MagicLinkResponseResult {
        requestedLogins += username
        return MagicLinkResponseResult.MagicLinkError(code = 0)
    }

    companion object {
        /** Every [completeLogin] call as (username, code), and every [requestLogin] call. */
        val completedLogins = CopyOnWriteArrayList<Pair<String, String>>()

        val requestedLogins = CopyOnWriteArrayList<String>()
    }
}

class ScreenshotAccountRepository : AccountRepository {
    override fun session(): UserSession = UserSession.UnauthorizedUser
    override fun isLoggedIn(): Boolean = loggedIn
    override fun userEmail(): String? = email
    override suspend fun loginWithToken(email: String?, token: String?): Boolean {
        tokenLogins += email to token
        return canSignIn
    }
    override suspend fun prepareSignIn(email: String?): Boolean {
        preparedSignIns += email
        return canSignIn
    }
    override suspend fun logout() = Unit
    override suspend fun rememberLogout() = Unit
    override suspend fun finishLogout() = Unit
    override fun accountChanges(): Flow<AccountStatus> = emptyFlow()
    override suspend fun verificationStatus(): AccountStatus = AccountStatus.Unknown

    companion object {
        var canSignIn = true
        @JvmStatic
        var loggedIn: Boolean = false

        @JvmStatic
        var email: String? = null

        /** Every [loginWithToken] call as (email, token), for tests that check sign-in. */
        val tokenLogins = mutableListOf<Pair<String?, String?>>()

        val preparedSignIns = mutableListOf<String?>()
    }
}

class ScreenshotSyncStatusRepository(
    private val noteSyncTimes: SyncTimes<Note> = SyncTimes(emptyMap()),
    initialOnline: Boolean = true,
) : SyncStatusRepository {
    private val isOnline = MutableStateFlow(initialOnline)
    private val revision = MutableStateFlow(0L)
    private val _syncState = MutableStateFlow(computeState())

    override val syncState: StateFlow<SyncStatusState> = _syncState.asStateFlow()

    init {
        noteSyncTimes.addListener(
            object : SyncTimes.SyncTimeListener {
                override fun onRemove(entityId: String?) {
                    notifyChanged()
                }

                override fun onUpdate(entityId: String?, lastSyncTime: Calendar?, isSynced: Boolean) {
                    notifyChanged()
                }
            },
        )
    }

    fun setOnline(online: Boolean) {
        isOnline.value = online
        notifyChanged()
    }

    fun notifyChanged() {
        revision.value = revision.value + 1L
        _syncState.value = computeState()
    }

    override fun observeNoteSyncState(noteKey: String): Flow<NoteSyncState> = combine(
        isOnline,
        revision,
    ) { online, _ ->
        NoteSyncState(
            noteKey = noteKey,
            isSynced = noteSyncTimes.isSynced(noteKey),
            lastSyncTime = noteSyncTimes.getLastSyncTime(noteKey),
            isOnline = online,
            isSyncing = !noteSyncTimes.isSynced(noteKey),
        )
    }

    override fun isNoteSynced(noteKey: String?): Boolean = noteSyncTimes.isSynced(noteKey)

    private fun computeState(): SyncStatusState {
        val unsynced = noteSyncTimes.getUnsyncedKeys()
        val online = isOnline.value
        val connectionState = when {
            !online -> SyncConnectionState.OFFLINE
            unsynced.isNotEmpty() -> SyncConnectionState.SYNCING
            else -> SyncConnectionState.ONLINE
        }
        return SyncStatusState(
            connectionState = connectionState,
            isOnline = online,
            unsyncedNoteKeys = unsynced,
            markedNoteKeys = unsynced,
        )
    }
}
