package com.automattic.simplenote.repositories

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.usecases.GetTagsUseCase
import com.automattic.simplenote.viewmodels.TagsViewModel
import com.simperium.client.Bucket
import com.simperium.client.Query
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * Benchmark harness on 500 tags (450 regular + 50 collaborator emails) and 1,000 notes
 * (including trashed notes) measuring query counts and wall-clock latency for [SimperiumTagsRepository.allTags]
 * and a 5-character [TagsViewModel.search] sequence.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TagsPerformanceBenchmarkTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    @Test
    fun benchmarkAllTagsAndFiveCharacterSearchSequence() = runTest {
        val dataset = createBenchmarkDataset(
            regularTagCount = 450,
            collaboratorTagCount = 50,
            noteCount = 1_000,
        )
        val harness = createCountingBuckets(dataset.tags, dataset.notes)
        val repository = SimperiumTagsRepository(
            harness.tagsBucket,
            harness.notesBucket,
            coroutinesTestRule.testDispatcher,
        )
        val collaboratorsRepository = SimperiumCollaboratorsRepository(
            harness.notesBucket,
            coroutinesTestRule.testDispatcher,
        )
        val useCase = GetTagsUseCase(repository, collaboratorsRepository)
        val viewModel = TagsViewModel(repository, useCase)

        // Warm-up pass
        repository.allTags()
        harness.resetCounts()

        // Measure allTags()
        val iterations = 5
        var lastAllTagsCount = 0
        val allTagsNanos = measureNanoTime {
            repeat(iterations) {
                lastAllTagsCount = useCase.allTags().size
            }
        }
        val allTagsTagQueriesPerRun = harness.tagSearchCount.get() / iterations
        val allTagsNoteSearchPerRun = harness.noteSearchCount.get() / iterations
        val allTagsNoteCountPerRun = harness.noteCountQueryCount.get() / iterations
        val allTagsTotalQueriesPerRun = allTagsTagQueriesPerRun + allTagsNoteSearchPerRun + allTagsNoteCountPerRun
        val allTagsAvgMs = (allTagsNanos / iterations) / 1_000_000.0

        assertEquals(450, lastAllTagsCount)
        assertEquals(1, allTagsTagQueriesPerRun)
        assertEquals(1, allTagsNoteSearchPerRun)
        assertEquals(0, allTagsNoteCountPerRun)
        assertEquals(2, allTagsTotalQueriesPerRun)

        // Measure 5-character search sequence ("t", "ta", "tag", "tag1", "tag10") after start()
        viewModel.start()
        harness.resetCounts()

        val searchSequence = listOf("t", "ta", "tag", "tag1", "tag10")
        val searchNanos = measureNanoTime {
            for (query in searchSequence) {
                viewModel.search(query)
            }
        }
        val searchTagQueries = harness.tagSearchCount.get()
        val searchNoteSearchQueries = harness.noteSearchCount.get()
        val searchNoteCountQueries = harness.noteCountQueryCount.get()
        val searchTotalQueries = searchTagQueries + searchNoteSearchQueries + searchNoteCountQueries
        val searchMs = searchNanos / 1_000_000.0

        assertEquals(0, searchTotalQueries)
        assertEquals("tag10", viewModel.uiState.value?.searchQuery)
        assertEquals(true, viewModel.uiState.value?.searchUpdate)
        assertTrue(viewModel.uiState.value?.tagItems?.isNotEmpty() == true)

        println(
            "BENCHMARK_RESULT allTags: totalQueries=$allTagsTotalQueriesPerRun " +
                "(tagSearch=$allTagsTagQueriesPerRun, noteSearch=$allTagsNoteSearchPerRun, noteCount=$allTagsNoteCountPerRun) " +
                "avgMs=${"%.3f".format(allTagsAvgMs)}"
        )
        println(
            "BENCHMARK_RESULT search5Chars: totalQueries=$searchTotalQueries " +
                "(tagSearch=$searchTagQueries, noteSearch=$searchNoteSearchQueries, noteCount=$searchNoteCountQueries) " +
                "totalMs=${"%.3f".format(searchMs)}"
        )
    }

    private data class BenchmarkDataset(
        val tags: List<Tag>,
        val notes: List<Note>,
    )

    private data class CountingBuckets(
        val tagsBucket: Bucket<Tag>,
        val notesBucket: Bucket<Note>,
        val tagSearchCount: AtomicInteger,
        val noteSearchCount: AtomicInteger,
        val noteCountQueryCount: AtomicInteger,
    ) {
        fun resetCounts() {
            tagSearchCount.set(0)
            noteSearchCount.set(0)
            noteCountQueryCount.set(0)
        }
    }

    private fun createBenchmarkDataset(
        regularTagCount: Int,
        collaboratorTagCount: Int,
        noteCount: Int,
    ): BenchmarkDataset {
        val tags = ArrayList<Tag>(regularTagCount + collaboratorTagCount)
        for (i in 0 until regularTagCount) {
            val name = "tag%03d".format(i)
            tags.add(Tag(name).apply { this.name = name })
        }
        for (i in 0 until collaboratorTagCount) {
            val email = "collab%03d@example.com".format(i)
            tags.add(Tag(email).apply { this.name = email })
        }

        val notes = ArrayList<Note>(noteCount)
        for (i in 0 until noteCount) {
            val note = Note("note-$i")
            val assignedTags = listOf(
                tags[i % regularTagCount].name,
                tags[(i * 7 + 3) % regularTagCount].name,
                tags[(i * 13 + 11) % regularTagCount].name,
                tags[regularTagCount + (i % collaboratorTagCount)].name,
            )
            note.tags = assignedTags
            if (i % 10 == 0) {
                note.isDeleted = true
            }
            notes.add(note)
        }
        return BenchmarkDataset(tags, notes)
    }

    private fun createCountingBuckets(
        tags: List<Tag>,
        notes: List<Note>,
    ): CountingBuckets {
        val tagsBucket = mock<Bucket<Tag>>()
        val notesBucket = mock<Bucket<Note>>()
        val tagSearchCount = AtomicInteger(0)
        val noteSearchCount = AtomicInteger(0)
        val noteCountQueryCount = AtomicInteger(0)

        whenever(tagsBucket.query()).thenAnswer { Query<Tag>(tagsBucket) }
        whenever(notesBucket.query()).thenAnswer { Query<Note>(notesBucket) }

        whenever(tagsBucket.searchObjects(any())).thenAnswer { invocation ->
            tagSearchCount.incrementAndGet()
            val query = invocation.getArgument<Query<Tag>>(0)
            val likeCondition = query.conditions.firstOrNull {
                it.key == Tag.NAME_PROPERTY && it.comparisonType == Query.ComparisonType.LIKE
            }
            val matched = if (likeCondition != null) {
                val needle = likeCondition.subject.toString().trim('%')
                tags.filter { it.name.contains(needle, ignoreCase = true) }
            } else {
                tags
            }
            fakeCursor(matched)
        }

        whenever(notesBucket.searchObjects(any())).thenAnswer {
            noteSearchCount.incrementAndGet()
            fakeCursor(notes)
        }

        whenever(notesBucket.count(any<Query<Note>>())).thenAnswer { invocation ->
            noteCountQueryCount.incrementAndGet()
            val query = invocation.getArgument<Query<Note>>(0)
            val tagCondition = query.conditions.firstOrNull {
                it.key == Note.TAGS_PROPERTY && it.comparisonType == Query.ComparisonType.EQUAL_TO
            }
            val targetTag = tagCondition?.subject?.toString()
            if (targetTag == null) {
                notes.size
            } else {
                notes.count { note -> targetTag in note.tags }
            }
        }

        return CountingBuckets(
            tagsBucket = tagsBucket,
            notesBucket = notesBucket,
            tagSearchCount = tagSearchCount,
            noteSearchCount = noteSearchCount,
            noteCountQueryCount = noteCountQueryCount,
        )
    }

    private fun <T : com.simperium.client.BucketObject> fakeCursor(items: List<T>): Bucket.ObjectCursor<T> {
        val cursor = mock<Bucket.ObjectCursor<T>>()
        var index = -1
        whenever(cursor.count).thenReturn(items.size)
        whenever(cursor.moveToNext()).thenAnswer {
            index++
            index < items.size
        }
        whenever(cursor.getObject()).thenAnswer { items[index] }
        return cursor
    }
}
