package com.automattic.simplenote.models

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteFullException
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.BackgroundWrites
import com.simperium.android.DatabaseMaintenance
import com.simperium.android.GuardedAndroidClient
import com.simperium.android.PersistentStore
import com.simperium.android.SearchStatements
import com.simperium.client.BucketSchema.Index
import kotlinx.coroutines.Dispatchers
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DatabaseIndexStubsTest {
    private val notes = StoredNotes()
    private var database = notes.database
    private val backgroundWrites = BackgroundWrites()
    private var isSaving = false

    /** Runs as each part that is due asks for the free storage, which is just before it starts. */
    private var asPartStarts: () -> Unit = {}

    private val maintenance = DatabaseMaintenance(
        { database },
        { isSaving },
        { backgroundWrites.isDiscarding },
        { asPartStarts(); Long.MAX_VALUE },
        Dispatchers.Unconfined,
    )

    @Test
    fun theIndexesBecomeStubsThatSimperiumLeavesAlone() {
        notes.addNotes(10)

        hideAndRun()
        // Both make Simperium's store again, which creates the indexes that are missing.
        PersistentStore(database)
        SearchStatements(database, Note.BUCKET_NAME, Note.Schema())

        assertEquals(STUBS, indexes())
    }

    @Test
    fun theFileShrinksAndEveryQueryGivesTheSame() {
        notes.addNotes(400)
        val before = notes.results()
        val size = size()

        hideAndRun()

        assertEquals(STUBS, indexes())
        assertEquals(before, notes.results())
        assertTrue("$size -> ${size()}", size() < size * 3 / 4)
        assertEquals("ok", database.rawQuery("PRAGMA integrity_check", null).use {
            it.moveToFirst()
            it.getString(0)
        })
    }

    @Test
    fun withoutAutoVacuumTheSpaceIsKeptForLater() {
        val notes = StoredNotes(autoVacuum = 0)
        database = notes.database
        notes.addNotes(400)
        val size = size()

        hideAndRun()

        assertEquals(STUBS, indexes())
        assertEquals(size, size())
        assertTrue(notes.long("PRAGMA freelist_count") > 0)
    }

    @Test
    fun aDropThatFailsHalfwayLosesNothingAndWorksTheNextTime() {
        notes.addNotes(30)
        val indexes = indexes()
        val rows = notes.long("SELECT count(*) FROM indexes")
        val real = database
        database = spy(real)
        var isFull = true
        doAnswer { call ->
            if (isFull) throw SQLiteFullException()
            real.execSQL(call.getArgument(0))
        }.whenever(database).execSQL(argThat<String> { startsWith("CREATE INDEX") })

        hideAndRun()

        assertFalse(real.inTransaction())
        assertEquals(indexes, indexes())
        assertEquals(rows, notes.long("SELECT count(*) FROM indexes"))
        isFull = false
        hideAndRun()
        assertEquals(STUBS, indexes())
    }

    @Test
    fun comingBackDuringTheWorkStopsBeforeTheNextPart() = assertStopsAfterTheFirstPart {
        maintenance.onShown()
    }

    @Test
    fun aSaveDuringTheWorkStopsBeforeTheNextPart() {
        val fixture = NotesBucketFixture(database)
        assertStopsAfterTheFirstPart {
            fixture.bucket.newObject("typed").apply { content = "typed meanwhile" }.save()
            isSaving = fixture.bucket.hasUnstoredChanges()
        }

        fixture.pool.runAll()

        assertTrue(notes.data("typed").contains("typed meanwhile"))
    }

    @Test
    fun aLogoutDuringTheWorkStopsBeforeTheNextPart() {
        val finish = CountDownLatch(1)
        var logout: Thread? = null

        assertStopsAfterTheFirstPart {
            val started = CountDownLatch(1)
            logout = thread {
                backgroundWrites.discardDuring {
                    started.countDown()
                    finish.await()
                }
            }
            started.await()
        }

        finish.countDown()
        logout?.join()
    }

    @Test
    fun aDatabaseMadeBy240UpdatesWithoutAChangeToWhatIsShown() {
        val newNames = listOf(
            Note.HAS_COLLABORATORS_INDEX_NAME,
            Note.PUBLISHED_INDEX_NAME,
            Note.MARKDOWN_INDEX_NAME,
            Note.PREVIEW_INDEX_NAME,
        )
        notes.addNotes(300) { note ->
            val unread = listOf("creationDate", "modificationDate", "shareURL")
                .map { Index(it, note.diffableValue.get(it)) }
            Note.Schema().indexesFor(note).filterNot { it.name in newNames } + unread
        }
        val before = notes.results()
        val data = (0 until 300).map { notes.data("note$it") }

        hideAndRun()

        assertEquals(STUBS, indexes())
        assertEquals(data, (0 until 300).map { notes.data("note$it") })
        // The new columns are empty until the reindex, so only the keys and their order can be compared before it.
        assertEquals(before, notes.results())
        notes.reindex()
        assertEquals(before.keysOnly(), notes.results().keysOnly())
    }

    @Test
    fun aNewDatabaseGetsTheStubsAsItsStoreIsBuilt() {
        val context: Application = ApplicationProvider.getApplicationContext()
        val client = GuardedAndroidClient(context, { it }, { it })

        client.buildStorageProvider()

        assertEquals(STUBS, indexes(client.database))
    }

    @Test
    fun aDatabaseWithRowsIsLeftForLaterAsItsStoreIsBuilt() {
        val context: Application = ApplicationProvider.getApplicationContext()
        val client = GuardedAndroidClient(context, { it }, { it })
        PersistentStore(client.database)
        client.database.execSQL("DROP INDEX IF EXISTS index_key")
        client.database.execSQL("CREATE INDEX index_key ON indexes(bucket, key)")
        client.database.execSQL("INSERT INTO indexes VALUES ('note', 'note', 'pinned', 0)")

        client.buildStorageProvider()

        assertEquals("CREATE INDEX index_key ON indexes(bucket, key)", indexes(client.database)["index_key"])
    }

    private fun hideAndRun() = maintenance.run(maintenance.onHidden())

    private fun assertStopsAfterTheFirstPart(meanwhile: () -> Unit) {
        notes.addNotes(10)
        val valueIndex = indexes().getValue("index_value")
        var parts = 0
        asPartStarts = { if (parts++ == 0) meanwhile() }

        hideAndRun()

        assertEquals(STUBS.getValue("index_key"), indexes()["index_key"])
        assertEquals(valueIndex, indexes()["index_value"])
    }

    private fun indexes(of: SQLiteDatabase = database): Map<String, String> = of.rawQuery(
        "SELECT name, sql FROM sqlite_master WHERE name IN ('index_key', 'index_value') ORDER BY name",
        null,
    ).use { cursor -> buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1)) } }

    private fun size() = File(database.path).length()

    private fun Map<String, List<String>>.keysOnly() =
        mapValues { (name, rows) -> if ("count" in name) rows else rows.map { it.split("|")[1] } }

    companion object {
        // The Simperium client reads a key store of the version Robolectric's Bouncy Castle refuses.
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @BeforeClass
        @JvmStatic
        fun allowOldKeyStores() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @AfterClass
        @JvmStatic
        fun refuseOldKeyStores() {
            System.clearProperty(BKS_V1_PROPERTY)
        }

        private val STUBS = mapOf(
            "index_key" to "CREATE INDEX index_key ON indexes(bucket) WHERE 0",
            "index_value" to "CREATE INDEX index_value ON indexes(bucket) WHERE 0",
        )
    }
}
