package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.repositories.NotesExportSource
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.search.SearchQueryBuilder
import com.simperium.android.SearchStatements
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.ref.WeakReference
import java.util.Calendar

/** An export of a real note database, while its notes change. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NotesExportStreamingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val database: SQLiteDatabase = SQLiteDatabase.create(null)
    private lateinit var fixture: NotesBucketFixture
    private lateinit var repository: SimperiumNotesRepository
    private lateinit var destination: File

    @Before
    fun setUp() {
        fixture = NotesBucketFixture(database)
        fixture.pool.holds = false
        val statements = SearchStatements(database, Note.BUCKET_NAME, Note.Schema())
        repository = SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), Dispatchers.Unconfined) {
            statements
        }
        destination = folder.newFile("simplenote.json")
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun aNoteRestoredDuringTheExportIsInItOnce() {
        add("a", "first")
        add("b", "in the trash") { isDeleted = true }
        duringTheExport { repository.setTrashed(listOf("b"), false) }

        assertTrue(export())

        assertEquals(listOf("a", "b"), exportedIds().sorted())
    }

    @Test
    fun aNoteTrashedDuringTheExportIsInItOnce() {
        add("a", "first")
        add("b", "second")
        duringTheExport { repository.setTrashed(listOf("a"), true) }

        assertTrue(export())

        assertEquals(listOf("a", "b"), exportedIds().sorted())
    }

    @Test
    fun anExportThatFailsHalfwayLeavesTheFileAsItWas() {
        destination.writeText("the old backup")
        add("a", "first")
        add("b", "second")
        var reads = 0
        fixture.ghosts.beforeRead = { if (++reads == 2) error("the database fails") }

        assertFalse(export())

        assertEquals("the old backup", destination.readText())
    }

    @Test
    fun aLogoutDuringTheExportFailsItAndLeavesTheFileAsItWas() {
        destination.writeText("the old backup")
        add("a", "first")
        add("b", "second")
        duringTheExport { fixture.bucket.reset() }

        assertFalse(export())

        assertEquals("the old backup", destination.readText())
    }

    @Test
    fun theUnsyncedExportHasTheNotesThatHaveNotSynced() = runBlocking {
        add("synced", "as the server has it")
        add("edited", "as the server has it")
        add("trashed", "as the server has it")
        add("waiting", "as the server has it")
        add("gone", "deleted for good") { isDeleted = true }
        fixture.bucket.get("edited").apply { content = "edited here" }.save()
        repository.setTrashed(listOf("trashed"), true)
        repository.createNote("never synced", "new")
        repository.permanentlyDelete("gone")
        // Saved, and not stored yet.
        fixture.pool.holds = true
        fixture.bucket.get("waiting").apply { content = "still waiting" }.save()
        repository.createNote("waiting too", "unstored")

        assertTrue(export(unsyncedOnly = true))

        val export = JSONObject(destination.readText())
        assertEquals(listOf("edited", "new", "waiting", "unstored"), ids(export.getJSONArray("activeNotes")))
        assertEquals(listOf("trashed"), ids(export.getJSONArray("trashedNotes")))
        val waiting = export.getJSONArray("activeNotes").getJSONObject(2)
        assertEquals("still waiting", waiting.getString("content"))
    }

    @Test
    fun theFileIsWhatTheExportOfAListWrites() = runBlocking {
        add("a", "Title\nhttps://simplenote.com/a \\/ \"quoted\" café 🚀\t\u0001") {
            isPinned = true
            isMarkdownEnabled = true
            tags = listOf("zeta", "Alpha")
            isPublished = true
            setProperty(Note.PUBLISH_URL_PROPERTY, "abc123")
        }
        add("b", "trashed") { isDeleted = true }
        add("c", "")
        val fromList = folder.newFile("list.json")
        NotesExport.write(context.contentResolver, Uri.fromFile(fromList), false, repository.allNotesForExport())

        assertTrue(export())

        assertEquals(fromList.readText(), destination.readText())
    }

    @Test
    fun aLongExportHoldsOneNoteAtATime() {
        database.beginTransaction()
        repeat(LONG_EXPORT) { add("note%05d".format(it), "Note $it\n" + "word ".repeat(800)) }
        database.setTransactionSuccessful()
        database.endTransaction()
        val read = ArrayList<WeakReference<Note>>()
        var mostHeld = 0
        val counting = object : NotesRepository by repository {
            override suspend fun openNotesForExport(): NotesExportSource {
                val source = checkNotNull(repository.openNotesForExport())
                return object : NotesExportSource by source {
                    override suspend fun note(key: String): Note? = source.note(key)?.also { note ->
                        read.add(WeakReference(note))
                        if (read.size % 500 == 0) {
                            System.gc()
                            mostHeld = maxOf(mostHeld, read.count { it.get() != null })
                        }
                    }
                }
            }
        }

        assertTrue(export(from = counting))

        assertEquals(LONG_EXPORT, exportedIds().toSet().size)
        assertEquals(LONG_EXPORT, exportedIds().size)
        assertTrue("$mostHeld notes held at once", mostHeld in 1..2)
    }

    @Test
    fun noCopyOfTheNotesIsLeftBehind() {
        add("a", "first")
        val cache = folder.newFolder("cache")

        assertTrue(export(cache = cache))
        assertEquals(emptyList<String>(), cache.list()!!.toList())

        fixture.ghosts.beforeRead = { error("the database fails") }
        assertFalse(export(cache = cache))
        assertEquals(emptyList<String>(), cache.list()!!.toList())

        // As a process killed during an export leaves it.
        File(cache, "notes-export-123.tmp").writeText("note text")
        File(cache, "other").writeText("kept")
        NotesExport.deleteLeftovers(cache)
        assertEquals(listOf("other"), cache.list()!!.toList())
    }

    @Test
    fun datesAreCutToTheMillisecondAsBefore() {
        assertEquals("2013-09-12T20:47:03.123Z", Note.numberToDateString(1379018823.1239))
        assertEquals("2013-09-12T20:47:03.000Z", Note.numberToDateString(1379018823L))
    }

    private fun add(key: String, content: String, change: Note.() -> Unit = {}) =
        fixture.addSyncedNote(key, content) {
            creationDate = Calendar.getInstance()
            modificationDate = creationDate
            change()
        }

    private fun export(
        unsyncedOnly: Boolean = false,
        from: NotesRepository = repository,
        cache: File = folder.root,
    ): Boolean = runBlocking {
        NotesExport.write(context.contentResolver, Uri.fromFile(destination), unsyncedOnly, from, cache) != null
    }

    /** Runs [change] once, as soon as the export has begun to read the notes. */
    private fun duringTheExport(change: suspend () -> Unit) {
        fixture.ghosts.beforeRead = {
            fixture.ghosts.beforeRead = {}
            runBlocking { change() }
        }
    }

    private fun exportedIds(): List<String> {
        val export = JSONObject(destination.readText())
        return ids(export.getJSONArray("activeNotes")) + ids(export.getJSONArray("trashedNotes"))
    }

    private fun ids(notes: JSONArray) = (0 until notes.length()).map { notes.getJSONObject(it).getString("id") }

    private companion object {
        // Keys are read a thousand at a time.
        const val LONG_EXPORT = 2_500
    }
}
