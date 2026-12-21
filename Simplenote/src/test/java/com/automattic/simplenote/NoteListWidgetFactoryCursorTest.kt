package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.simperium.client.Bucket
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.kotlin.anyOrNull

class NoteListWidgetFactoryCursorTest {
    @Test
    @Suppress("UNCHECKED_CAST")
    fun failedRefreshKeepsLastGoodRowsUntilLaterSuccess() {
        val context = mock(Context::class.java)
        val intent = mock(Intent::class.java)
        val repository = mock(NotesRepository::class.java)
        val initialCursor = cursorOf(2)
        val replacementCursor = cursorOf(4)

        mockStatic(WidgetStreams::class.java).use { streams ->
            streams.`when`<NotesRepository> { WidgetStreams.notesRepository(context) }.thenReturn(repository)
            streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
                .thenReturn(NoteQueryResult.Notes(initialCursor, null))
                .thenReturn(NoteQueryResult.InvalidQuery)
                .thenReturn(NoteQueryResult.Notes(replacementCursor, null))

            val factory = NoteListWidgetFactory(context, intent)

            factory.onDataSetChanged()
            assertEquals(2, factory.count)
            // The rows are copied, so the cursor is closed at once.
            verify(initialCursor).close()

            factory.onDataSetChanged()
            assertEquals(2, factory.count)

            factory.onDataSetChanged()
            assertEquals(4, factory.count)
            verify(replacementCursor).close()

            factory.onDestroy()
            assertEquals(0, factory.count)
        }
    }

    /** A cursor over [count] notes, each with a key of its own. */
    @Suppress("UNCHECKED_CAST")
    private fun cursorOf(count: Int): Bucket.ObjectCursor<Note> {
        val cursor = mock(Bucket.ObjectCursor::class.java) as Bucket.ObjectCursor<Note>
        val notes = List(count) { index ->
            mock(Note::class.java).also { `when`(it.simperiumKey).thenReturn("note$index") }
        }
        var position = -1
        `when`(cursor.count).thenReturn(count)
        `when`(cursor.moveToPosition(anyInt())).thenAnswer { call ->
            position = call.getArgument(0)
            position in 0 until count
        }
        `when`(cursor.getObject()).thenAnswer { notes[position] }
        return cursor
    }
}
