package com.automattic.simplenote.models

import android.content.SharedPreferences
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.client.Bucket
import com.simperium.client.Query
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@ExperimentalCoroutinesApi
class NoteIndexBackfillTest {
    private lateinit var bucket: Bucket<Note>
    private lateinit var prefs: SharedPreferences
    private lateinit var editor: SharedPreferences.Editor

    @Before
    fun setUp() {
        bucket = mock()
        prefs = mock()
        editor = mock()

        whenever(bucket.query()).thenAnswer { Query<Note>(bucket) }
        whenever(prefs.edit()).thenReturn(editor)
        whenever(editor.putInt(any(), any())).thenReturn(editor)
    }

    @Test
    fun backfillSkipsWhenAlreadyAtCurrentVersion() = runTest {
        whenever(prefs.getInt(PrefUtils.PREF_NOTE_INDEX_VERSION, 0))
            .thenReturn(NoteIndexBackfill.CURRENT_INDEX_VERSION)

        val backfill = NoteIndexBackfill(bucket, prefs, StandardTestDispatcher(testScheduler))
        val job = backfill.backfillIfNeeded()

        assertNull(job)
        verify(bucket, never()).query()
    }

    @Test
    fun backfillReindexesOnlyUnindexedRowsOffMainThreadAndMarksVersionComplete() = runTest {
        whenever(prefs.getInt(PrefUtils.PREF_NOTE_INDEX_VERSION, 0)).thenReturn(0)

        val indexedNote = mock<Note>()
        val legacyNote = mock<Note>()
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        var row = -1

        whenever(cursor.getColumnIndex(Note.HAS_COLLABORATORS_INDEX_NAME)).thenReturn(0)
        whenever(cursor.getColumnIndex(Note.PUBLISHED_INDEX_NAME)).thenReturn(1)
        whenever(cursor.getColumnIndex(Note.MARKDOWN_INDEX_NAME)).thenReturn(2)
        whenever(cursor.getColumnIndex(Note.PREVIEW_INDEX_NAME)).thenReturn(3)
        whenever(cursor.moveToNext()).thenAnswer {
            row++
            row < 2
        }
        whenever(cursor.isNull(any())).thenAnswer { invocation ->
            val col = invocation.getArgument<Int>(0)
            // Row 0 is already indexed; row 1 is missing the published column.
            row == 1 && col == 1
        }
        whenever(cursor.getObject()).thenAnswer {
            if (row == 0) indexedNote else legacyNote
        }
        whenever(bucket.searchObjects(any())).thenReturn(cursor)

        val dispatcher = StandardTestDispatcher(testScheduler)
        val backfill = NoteIndexBackfill(bucket, prefs, dispatcher)
        val job = backfill.backfillIfNeeded()

        // Does not run synchronously before dispatcher advances.
        verify(bucket, never()).searchObjects(any())

        testScheduler.advanceUntilIdle()
        assertEquals(true, job?.isCompleted)

        verify(indexedNote, never()).save()
        verify(legacyNote).save()
        verify(cursor).close()
        verify(editor).putInt(PrefUtils.PREF_NOTE_INDEX_VERSION, NoteIndexBackfill.CURRENT_INDEX_VERSION)
        verify(editor).apply()
    }
}
