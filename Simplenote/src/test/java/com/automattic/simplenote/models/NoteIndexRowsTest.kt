package com.automattic.simplenote.models

import android.app.Application
import com.simperium.client.BucketSchema.Index
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The rows the app no longer writes, which 2.40 and earlier versions of this app did. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoteIndexRowsTest {
    private val notes = StoredNotes()

    @Test
    fun theRowsLeaveOutOnlyTheNamesNothingReads() {
        val note = Note("note", notes.properties(0))

        val written = Note.Schema().indexesFor(note).map { it.name }

        val expected = note.diffableValue.keys().asSequence().toList()
            .flatMap { name -> List(note.diffableValue.optJSONArray(name)?.length() ?: 1) { name } }
            .minus(UNREAD) + NoteIndexer().index(note).map { it.name }
        assertEquals(expected.sorted(), written.sorted())
    }

    @Test
    fun reindexingDropsTheRowsAndEveryQueryGivesTheSame() {
        notes.addNotes(120) { note -> Note.Schema().indexesFor(note) + unreadRows(note.diffableValue) }
        val before = notes.results()

        notes.reindex()

        assertEquals(0, notes.long("SELECT count(*) FROM indexes WHERE name IN (${UNREAD.joinToString { "'$it'" }})"))
        assertEquals(before, notes.results())
    }

    private fun unreadRows(properties: JSONObject) = UNREAD.map { Index(it, properties.get(it)) }

    private companion object {
        val UNREAD = listOf("creationDate", "modificationDate", "shareURL")
    }
}
