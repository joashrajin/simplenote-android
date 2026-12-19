package com.automattic.simplenote.models

import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.di.IoDispatcher
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.client.Bucket
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Runs a one-time background reindex on app upgrade so existing local notes receive the metadata
 * index columns added to [NoteIndexer] without blocking [Simplenote.onCreate].
 */
@Singleton
class NoteIndexBackfill @Inject constructor(
    private val notesBucket: Bucket<Note>,
    private val sharedPreferences: SharedPreferences,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    private val started = AtomicBoolean(false)

    fun backfillIfNeeded(): Job? {
        if (sharedPreferences.getInt(PrefUtils.PREF_NOTE_INDEX_VERSION, 0) >= CURRENT_INDEX_VERSION) {
            return null
        }
        if (!started.compareAndSet(false, true)) {
            return null
        }
        return CoroutineScope(SupervisorJob() + ioDispatcher).launch {
            try {
                reindexUnindexedNotes()
                sharedPreferences.edit {
                    putInt(PrefUtils.PREF_NOTE_INDEX_VERSION, CURRENT_INDEX_VERSION)
                }
            } catch (exception: CancellationException) {
                started.set(false)
                throw exception
            } catch (exception: Exception) {
                started.set(false)
                Log.e(Simplenote.TAG, "Failed to backfill note metadata indexes", exception)
            }
        }
    }

    private fun reindexUnindexedNotes() {
        val query = notesBucket.query().include(*REQUIRED_NEW_INDEX_COLUMNS)
        query.execute().use { cursor ->
            val columnIndexes = REQUIRED_NEW_INDEX_COLUMNS.map { cursor.getColumnIndex(it) }
            while (cursor.moveToNext()) {
                val missingIndex = columnIndexes.any { index -> index < 0 || cursor.isNull(index) }
                if (missingIndex) {
                    cursor.getObject()?.save()
                }
            }
        }
    }

    companion object {
        const val CURRENT_INDEX_VERSION = 1

        private val REQUIRED_NEW_INDEX_COLUMNS = arrayOf(
            Note.HAS_COLLABORATORS_INDEX_NAME,
            Note.PUBLISHED_INDEX_NAME,
            Note.MARKDOWN_INDEX_NAME,
            Note.PREVIEW_INDEX_NAME,
        )
    }
}
