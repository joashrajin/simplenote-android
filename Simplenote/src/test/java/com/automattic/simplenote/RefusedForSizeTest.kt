package com.automattic.simplenote

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.hasUnstoredChanges
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.search.SearchQueryBuilder
import com.simperium.client.Bucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Simperium drops a change that the server refuses with a 413 and never sends it again. The note is then only here, so
 * logging out has to go on warning about it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RefusedForSizeTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = FakeSimperiumServer()
    private val app = SyncedApp(context, server)

    @After
    fun stopThreads() {
        app.kill()
        server.stop()
    }

    @Test
    fun anEditRefusedForItsSizeStillCountsAsUnsynced() {
        app.logIn("someone@example.com")
        @Suppress("UNCHECKED_CAST")
        val notes = app.buckets.getValue("note") as Bucket<Note>
        val repository = SimperiumNotesRepository(notes, SearchQueryBuilder(), Dispatchers.IO)
        fun hasUnsyncedNotes() = runBlocking { repository.hasUnsyncedNotes() }
        notes.newObject("note-1").apply { content = "Short" }.save()
        app.waitUntil("the note is synced") { !hasUnsyncedNotes() }
        assertFalse(hasUnsyncedNotes())
        server.maxChangeLength = 1_000

        notes.get("note-1").apply { content = "Long ".repeat(1_000) }.save()
        app.waitUntil("the app has handled the refusal") {
            server.sizeRefusals > 0 && !notes.hasUnstoredChanges() && app.allWaitingChanges().isEmpty()
        }

        assertTrue(hasUnsyncedNotes())
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
