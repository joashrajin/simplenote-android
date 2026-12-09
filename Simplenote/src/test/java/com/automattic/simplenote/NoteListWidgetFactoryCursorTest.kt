package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.simperium.client.Bucket
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.kotlin.anyOrNull

class NoteListWidgetFactoryCursorTest {
    @Test
    @Suppress("UNCHECKED_CAST")
    fun failedRefreshKeepsLastGoodCursorUntilLaterSuccess() {
        val context = mock(Context::class.java)
        val intent = mock(Intent::class.java)
        val repository = mock(NotesRepository::class.java)
        val initialCursor = mock(Bucket.ObjectCursor::class.java) as Bucket.ObjectCursor<Note>
        val replacementCursor = mock(Bucket.ObjectCursor::class.java) as Bucket.ObjectCursor<Note>

        `when`(initialCursor.count).thenReturn(2)
        `when`(replacementCursor.count).thenReturn(4)

        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<NotesRepository> { WidgetStreams.notesRepository(context) }.thenReturn(repository)
            streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .thenReturn(NoteQueryResult.Notes(initialCursor, null))
                .thenReturn(NoteQueryResult.InvalidQuery)
                .thenReturn(NoteQueryResult.Notes(replacementCursor, null))

            val factory = NoteListWidgetFactory(context, intent)

            factory.onDataSetChanged()
            assertEquals(2, factory.count)

            factory.onDataSetChanged()
            assertEquals(2, factory.count)
            verify(initialCursor, never()).close()

            factory.onDataSetChanged()
            assertEquals(4, factory.count)
            verify(initialCursor).close()
            verify(replacementCursor, never()).close()

            factory.onDestroy()
            assertEquals(0, factory.count)
            verify(replacementCursor).close()
        }
    }
}
