package com.automattic.simplenote.repositories

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NotesExport
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.search.SearchQueryBuilder
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import com.simperium.android.SearchStatements
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

/** Reads of the whole library, over Simperium's own SQLite store, with one note longer than a cursor window. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoteTooLongInLibraryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val database: SQLiteDatabase = SQLiteDatabase.create(null)
    private val fixture = NotesBucketFixture(database)
    private val statements = SearchStatements(database, Note.BUCKET_NAME, Note.Schema())
    private val repository =
        SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), Dispatchers.Unconfined) { statements }

    // Every character that JSON escapes or that takes more than one Java char, so that the pieces can't split one.
    private val longContent = "$LINK long \u00e9 \ud83d\ude80 \"\\\n".repeat(100_000)

    @Before
    fun setUp() {
        fixture.pool.holds = false
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun theExportHasEveryNoteAndAllOfTheLongOne() {
        add("a", "first")
        add("long", longContent) { tags = listOf("kept") }
        add("z", "last")

        val notes = export(unsyncedOnly = false)

        assertEquals(listOf("a", "long", "z"), notes.map { it.getString("id") })
        assertEquals(longContent, notes[1].getString("content"))
        assertEquals("kept", notes[1].getJSONArray("tags").getString(0))
    }

    @Test
    fun theExportHasALongNoteThatHasNotSynced() {
        add("long", "short")
        fixture.bucket.get("long").apply { content = longContent }.save()

        assertEquals(longContent, export(unsyncedOnly = false).single().getString("content"))
        assertEquals(longContent, export(unsyncedOnly = true).single().getString("content"))
    }

    @Test
    fun aListOfReferencesLeavesOutTheLongNote() = runBlocking {
        add("a", "see $LINK")
        add("long", longContent)
        add("z", "$LINK and $LINK")

        val references = repository.referencesTo(KEY)

        assertEquals(mapOf("a" to 1, "z" to 2), references.associate { it.key to it.count })
    }

    @Test
    fun aNoteWithoutAGhostIsFoundPastTheLongNote() = runBlocking {
        add("long", longContent)
        add("z", "wanted")
        fixture.ghosts.deleteGhost(fixture.bucket, "z")

        val note = repository.getNote("z")

        assertNotNull(note)
        assertEquals("wanted", note?.content)
    }

    @Test
    fun aLongNoteMeansThereAreUnsyncedNotesOrAFailedCheck() = runBlocking {
        add("long", longContent)

        // The screens take a check that failed for one that found unsynced notes.
        assertTrue(runCatching { repository.hasUnsyncedNotes() }.getOrDefault(true))
    }

    @Test
    fun aWalkThatEndsEarlyIsNotTakenForTheWholeLibrary() = runBlocking {
        add("a", "first")
        add("z", "last")
        fixture.walkStopsShortAsOnAndroid81()

        assertTrue(repository.hasUnsyncedNotes())
        assertTrue(runCatching { repository.allNotesForExport() }.isFailure)
    }

    private fun add(key: String, content: String, change: Note.() -> Unit = {}) =
        fixture.addSyncedNote(key, content) {
            creationDate = Calendar.getInstance()
            modificationDate = creationDate
            change()
        }

    private fun export(unsyncedOnly: Boolean): List<JSONObject> = runBlocking {
        val file = folder.newFile()
        val count = NotesExport.write(
            context.contentResolver, Uri.fromFile(file), unsyncedOnly, repository, folder.root
        )
        assertNotNull("The export failed", count)
        val notes = JSONObject(file.readText()).getJSONArray("activeNotes")
        List(notes.length()) { notes.getJSONObject(it) }
    }

    private companion object {
        const val KEY = "linked"
        const val LINK = "$SIMPLENOTE_LINK_PREFIX$KEY"
    }
}
