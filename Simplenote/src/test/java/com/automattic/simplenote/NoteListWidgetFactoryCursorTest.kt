package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import com.automattic.simplenote.models.MAX_READ_ATTEMPTS
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.simperium.client.Bucket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.MockedStatic
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.kotlin.anyOrNull

class NoteListWidgetFactoryCursorTest {
    private var openStreams: MockedStatic<WidgetStreams>? = null

    @Test
    @Suppress("UNCHECKED_CAST")
    fun failedRefreshKeepsLastGoodRowsUntilLaterSuccess() {
        val context = signedInContext()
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

    @Test
    fun aReloadWhoseRowsKeepChangingKeepsTheLastRows() {
        val failingCursors = ArrayList<Bucket.ObjectCursor<Note>>()
        val factory = factoryWithResults(NoteQueryResult.Notes(cursorOf(2), null)) {
            NoteQueryResult.Notes(alwaysFailingCursor().also(failingCursors::add), null)
        }

        // Reads again until it gives up.
        factory.onDataSetChanged()

        assertEquals(2, factory.count)
        assertEquals(MAX_READ_ATTEMPTS, failingCursors.size)
        failingCursors.forEach { verify(it).close() }
    }

    @Test
    fun aReloadThatThrowsAnythingElseKeepsTheLastRows() {
        val factory = factoryWithResults(NoteQueryResult.Notes(cursorOf(2), null)) {
            throw IllegalArgumentException("No such bucket")
        }

        factory.onDataSetChanged()

        assertEquals(2, factory.count)
    }

    @Test
    fun aCursorThatRepeatsANoteIsReadAgain() {
        val repeating = cursorOf("a", "b", "a")
        val factory = factoryWithResults(NoteQueryResult.Notes(cursorOf(), null)) { query ->
            NoteQueryResult.Notes(if (query == 1) repeating else cursorOf("a", "b", "c"), null)
        }

        factory.onDataSetChanged()

        assertEquals(3, factory.count)
        verify(repeating).close()
    }

    @Test
    fun aCursorThatCountsMoreRowsThanItHasIsReadAgain() {
        val short = cursorOf("a", "b", count = 3)
        val factory = factoryWithResults(NoteQueryResult.Notes(cursorOf(), null)) { query ->
            NoteQueryResult.Notes(if (query == 1) short else cursorOf("a", "b", "c"), null)
        }

        factory.onDataSetChanged()

        assertEquals(3, factory.count)
        verify(short).close()
    }

    /**
     * A factory that has loaded [first], and whose later reloads get [later] with the number of the reload's query,
     * counted from 1. The static mock lasts until the test ends.
     */
    private fun factoryWithResults(first: NoteQueryResult, later: (Int) -> NoteQueryResult): NoteListWidgetFactory {
        val context = signedInContext()
        val streams = mockStatic(WidgetStreams::class.java)
        openStreams = streams
        var queries = 0
        streams.`when`<NotesRepository> { WidgetStreams.notesRepository(context) }
            .thenReturn(mock(NotesRepository::class.java))
        streams.`when`<NoteQueryResult> { WidgetStreams.searchBlocking(anyOrNull(), anyOrNull()) }
            .thenReturn(first)
            .thenAnswer { later(++queries) }
        return NoteListWidgetFactory(context, mock(Intent::class.java), retryDelayMillis = 0)
            .apply { onDataSetChanged() }
    }

    /** A context in which no restored notes wait for a sign-in. */
    private fun signedInContext(): Context = mock(Context::class.java).also {
        `when`(it.getSharedPreferences(anyString(), anyInt())).thenReturn(mock(SharedPreferences::class.java))
    }

    @After
    fun closeStreams() {
        openStreams?.close()
    }

    /** A cursor over [count] notes, each with a key of its own. */
    private fun cursorOf(count: Int): Bucket.ObjectCursor<Note> = cursorOf(*Array(count) { "note$it" })

    /** A cursor whose rows are notes with [keys], and that counts [count] rows. */
    @Suppress("UNCHECKED_CAST")
    private fun cursorOf(vararg keys: String, count: Int = keys.size): Bucket.ObjectCursor<Note> {
        val cursor = mock(Bucket.ObjectCursor::class.java) as Bucket.ObjectCursor<Note>
        val notes = keys.map { key -> mock(Note::class.java).also { `when`(it.simperiumKey).thenReturn(key) } }
        var position = -1
        `when`(cursor.count).thenReturn(count)
        `when`(cursor.moveToPosition(anyInt())).thenAnswer { call ->
            position = call.getArgument(0)
            position in notes.indices
        }
        `when`(cursor.getObject()).thenAnswer { notes[position] }
        return cursor
    }

    /** A cursor that fails on every row, as one does whose query lost rows each time it ran again. */
    @Suppress("UNCHECKED_CAST")
    private fun alwaysFailingCursor(): Bucket.ObjectCursor<Note> {
        val cursor = mock(Bucket.ObjectCursor::class.java) as Bucket.ObjectCursor<Note>
        `when`(cursor.count).thenReturn(3)
        `when`(cursor.moveToPosition(anyInt())).thenThrow(IllegalStateException("Couldn't read row 0, col 0"))
        return cursor
    }
}
