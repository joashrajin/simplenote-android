package com.automattic.simplenote.repositories

import android.app.Application
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.NotesBucketFixture
import com.automattic.simplenote.models.savesToSync
import com.automattic.simplenote.search.SearchQueryBuilder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CountingNotesRepositoryTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val fixture = NotesBucketFixture()

    // Its writes wait for the test's scheduler before they read or save anything.
    private fun TestScope.repository() = CountingNotesRepository(
        SimperiumNotesRepository(fixture.bucket, SearchQueryBuilder(), StandardTestDispatcher(testScheduler)),
    )

    @Test
    fun aWriteIsUnfinishedFromItsCallUntilItHasSaved() = runTest {
        val repository = repository()
        fixture.addSyncedNote(KEY, "synced") { isMarkdownEnabled = true }
        val writes = listOf<suspend () -> Unit>(
            { repository.setPinned(listOf(KEY), true) },
            { repository.setPreviewEnabled(KEY, true) },
            { repository.setPublished(KEY, true) },
            { repository.setTrashed(listOf(KEY), true) },
            { repository.saveNote(fixture.bucket.get(KEY).apply { content = "typed" }) },
            { repository.createNote("new", "new-note") },
        )

        for (write in writes) {
            val savesBefore = fixture.bucket.savesToSync
            val job = launch(UnconfinedTestDispatcher(testScheduler)) { write() }
            assertTrue(repository.hasUnfinishedWrites())
            assertEquals(savesBefore, fixture.bucket.savesToSync)

            runCurrent()

            assertTrue(job.isCompleted)
            assertFalse(repository.hasUnfinishedWrites())
            assertEquals(savesBefore + 1, fixture.bucket.savesToSync)
        }
    }

    @Test
    fun aWriteThatFailsIsNotLeftUnfinished() = runTest {
        val repository = repository()

        val failure = runCatching { repository.createNote("new", "not a key") }

        assertTrue(failure.isFailure)
        assertFalse(repository.hasUnfinishedWrites())
    }

    private companion object {
        const val KEY = "note"
    }
}
