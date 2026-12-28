package com.automattic.simplenote.repositories

import com.automattic.simplenote.models.Note
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

/**
 * [repository], counting the writes that are under way. A write counts from its call until its caller goes on, so also
 * before it gets to the thread it saves on.
 */
class CountingNotesRepository @Inject constructor(
    private val repository: SimperiumNotesRepository,
) : NotesRepository by repository {
    private val unfinishedWrites = AtomicInteger()

    override fun hasUnfinishedWrites(): Boolean = unfinishedWrites.get() > 0

    override suspend fun createNote(content: String, key: String?): Note =
        counted { repository.createNote(content, key) }

    override suspend fun saveNote(note: Note) = counted { repository.saveNote(note) }

    override suspend fun setTrashed(keys: List<String>, trashed: Boolean): List<Note> =
        counted { repository.setTrashed(keys, trashed) }

    override suspend fun setPinned(keys: List<String>, pinned: Boolean): List<Note> =
        counted { repository.setPinned(keys, pinned) }

    override suspend fun setPreviewEnabled(key: String, enabled: Boolean): Note? =
        counted { repository.setPreviewEnabled(key, enabled) }

    override suspend fun setPublished(key: String, published: Boolean): Note? =
        counted { repository.setPublished(key, published) }

    private inline fun <T> counted(write: () -> T): T {
        unfinishedWrites.incrementAndGet()
        return try {
            write()
        } finally {
            unfinishedWrites.decrementAndGet()
        }
    }
}
