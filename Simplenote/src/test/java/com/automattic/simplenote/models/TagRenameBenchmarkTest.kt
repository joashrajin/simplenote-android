package com.automattic.simplenote.models

import com.automattic.simplenote.repositories.SimperiumTagsRepository
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.Query
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class TagRenameBenchmarkTest {

    @Test
    fun benchmark500NotesConfirmsZeroMainThreadCallsAndBucketOpReduction() {
        val noteCount = 500
        val mainThread = Thread.currentThread()

        // 1. Baseline: synchronous per-note loop on the caller ("main") thread
        // reproducing pre-fix Tag.renameTo (getCanonicalFromLexical + hasCanonicalOfLexical +
        // createTag + delete() inside the per-note loop).
        val baselineGetObjectCalls = AtomicInteger(0)
        val baselineNewObjectCalls = AtomicInteger(0)
        val baselineDeleteCalls = AtomicInteger(0)
        val baselineMainThreadBucketCalls = AtomicInteger(0)

        val baselineTagsBucket = mock<Bucket<Tag>>()
        val baselineNotesBucket = mock<Bucket<Note>>()
        val baselineCreatedTag = mock<Tag>()
        var baselineCreated = false

        whenever(baselineTagsBucket.getObject(any())).thenAnswer {
            baselineGetObjectCalls.incrementAndGet()
            if (Thread.currentThread() === mainThread) {
                baselineMainThreadBucketCalls.incrementAndGet()
            }
            if (baselineCreated) baselineCreatedTag else throw BucketObjectMissingException()
        }
        whenever(baselineTagsBucket.newObject(any())).thenAnswer {
            baselineNewObjectCalls.incrementAndGet()
            if (Thread.currentThread() === mainThread) {
                baselineMainThreadBucketCalls.incrementAndGet()
            }
            baselineCreated = true
            baselineCreatedTag
        }
        whenever(baselineCreatedTag.name).thenReturn(NEW_TAG)

        val baselineNotes = createNotes(noteCount)
        val baselineCursor = createCursor(baselineNotes)
        whenever(baselineNotesBucket.query()).thenAnswer { Query<Note>(baselineNotesBucket) }
        whenever(baselineNotesBucket.searchObjects(any())).thenAnswer {
            if (Thread.currentThread() === mainThread) {
                baselineMainThreadBucketCalls.incrementAndGet()
            }
            baselineCursor
        }

        val baselineOldTag = spy(Tag(TagUtils.hashTag(OLD_TAG))).apply {
            setBucket(baselineTagsBucket)
            name = OLD_TAG
        }
        doAnswer {
            baselineDeleteCalls.incrementAndGet()
            if (Thread.currentThread() === mainThread) {
                baselineMainThreadBucketCalls.incrementAndGet()
            }
            Unit
        }.whenever(baselineOldTag).delete()

        val baselineStartNs = System.nanoTime()
        baselineOldTag.findNotes(baselineNotesBucket, OLD_TAG).execute().use { cursor ->
            while (cursor.moveToNext()) {
                val note = cursor.getObject()
                val tagsNew = note.tags.filterTo(ArrayList()) { it != OLD_TAG }
                val canonical = TagUtils.getCanonicalFromLexical(baselineTagsBucket, NEW_TAG) ?: NEW_TAG
                if (!TagUtils.hasCanonicalOfLexical(baselineTagsBucket, NEW_TAG)) {
                    TagUtils.createTag(baselineTagsBucket, NEW_TAG, 0)
                }
                baselineOldTag.delete()
                if (tagsNew.none { TagUtils.hashTag(it) == TagUtils.hashTag(NEW_TAG) }) {
                    tagsNew.add(canonical)
                }
                note.tags = tagsNew
                note.save()
            }
        }
        val baselineMainThreadDurationMs = (System.nanoTime() - baselineStartNs) / 1_000_000.0
        val baselineTagBucketOps =
            baselineGetObjectCalls.get() + baselineNewObjectCalls.get() + baselineDeleteCalls.get()

        // 2. Post-fix: hoisted Tag.renameTo dispatched onto ioDispatcher via SimperiumTagsRepository.
        val postFixGetObjectCalls = AtomicInteger(0)
        val postFixNewObjectCalls = AtomicInteger(0)
        val postFixDeleteCalls = AtomicInteger(0)
        val postFixMainThreadBucketCalls = AtomicInteger(0)

        val postFixTagsBucket = mock<Bucket<Tag>>()
        val postFixNotesBucket = mock<Bucket<Note>>()
        val postFixCreatedTag = mock<Tag>()

        whenever(postFixTagsBucket.getObject(any())).thenAnswer {
            postFixGetObjectCalls.incrementAndGet()
            if (Thread.currentThread() === mainThread) {
                postFixMainThreadBucketCalls.incrementAndGet()
            }
            throw BucketObjectMissingException()
        }
        whenever(postFixTagsBucket.newObject(any())).thenAnswer {
            postFixNewObjectCalls.incrementAndGet()
            if (Thread.currentThread() === mainThread) {
                postFixMainThreadBucketCalls.incrementAndGet()
            }
            postFixCreatedTag
        }

        val postFixNotes = createNotes(noteCount)
        val postFixNotesByKey = postFixNotes.associateBy { it.simperiumKey }
        val postFixCursor = createCursor(postFixNotes)
        whenever(postFixNotesBucket.query()).thenAnswer { Query<Note>(postFixNotesBucket) }
        whenever(postFixNotesBucket.searchObjects(any())).thenAnswer {
            if (Thread.currentThread() === mainThread) {
                postFixMainThreadBucketCalls.incrementAndGet()
            }
            postFixCursor
        }
        whenever(postFixNotesBucket.get(any())).thenAnswer { invocation ->
            if (Thread.currentThread() === mainThread) {
                postFixMainThreadBucketCalls.incrementAndGet()
            }
            postFixNotesByKey.getValue(invocation.getArgument(0))
        }

        val postFixOldTag = spy(Tag(TagUtils.hashTag(OLD_TAG))).apply {
            setBucket(postFixTagsBucket)
            name = OLD_TAG
            setIndex(0)
        }
        doAnswer {
            postFixDeleteCalls.incrementAndGet()
            if (Thread.currentThread() === mainThread) {
                postFixMainThreadBucketCalls.incrementAndGet()
            }
            Unit
        }.whenever(postFixOldTag).delete()

        val ioExecutor = Executors.newSingleThreadExecutor()
        try {
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val repository = SimperiumTagsRepository(postFixTagsBucket, postFixNotesBucket, ioDispatcher)

            // Warm up coroutine machinery, SimperiumTagsRepository.renameTag, and the background
            // dispatcher thread so measurement reflects steady-state main-thread stall rather than
            // one-time JVM classloading.
            val warmupTag = mock<Tag>()
            whenever(warmupTag.simperiumKey).thenReturn("warmup")
            whenever(warmupTag.name).thenReturn("warmup")
            whenever(warmupTag.hasIndex()).thenReturn(true)
            whenever(warmupTag.index).thenReturn(0)
            runBlocking {
                repeat(50) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        repository.renameTag("warmup-new", warmupTag)
                    }.join()
                }
            }

            var mainThreadDispatchDurationMs = 0.0
            runBlocking {
                val dispatchStartNs = System.nanoTime()
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    assertTrue(repository.renameTag(NEW_TAG, postFixOldTag))
                }
                mainThreadDispatchDurationMs = (System.nanoTime() - dispatchStartNs) / 1_000_000.0
                job.join()
            }

            val postFixTagBucketOps =
                postFixGetObjectCalls.get() + postFixNewObjectCalls.get() + postFixDeleteCalls.get()
            val reduction = baselineTagBucketOps - postFixTagBucketOps
            val minExpectedReduction = 3 * noteCount - 3

            println(
                "TagRenameBenchmark (M=$noteCount): " +
                    "baselineTagOps=$baselineTagBucketOps, postFixTagOps=$postFixTagBucketOps, " +
                    "reduction=$reduction (minExpected=$minExpectedReduction), " +
                    "baselineMainThreadCalls=${baselineMainThreadBucketCalls.get()}, " +
                    "postFixMainThreadCalls=${postFixMainThreadBucketCalls.get()}, " +
                    "baselineMainThreadMs=$baselineMainThreadDurationMs, " +
                    "postFixMainThreadDispatchMs=$mainThreadDispatchDurationMs"
            )

            assertEquals(1, postFixGetObjectCalls.get())
            assertEquals(1, postFixNewObjectCalls.get())
            assertEquals(1, postFixDeleteCalls.get())
            assertEquals(0, postFixMainThreadBucketCalls.get())
            assertTrue(
                "Expected main-thread stall < 10.0 ms, was $mainThreadDispatchDurationMs ms",
                mainThreadDispatchDurationMs < 10.0
            )
            assertTrue(
                "Expected tag-bucket op reduction >= $minExpectedReduction, was $reduction",
                reduction >= minExpectedReduction
            )
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    private fun createNotes(count: Int): List<Note> = List(count) { idx ->
        mock<Note>().also {
            whenever(it.simperiumKey).thenReturn("note-$idx")
            whenever(it.tags).thenReturn(listOf(OLD_TAG, "keep-$idx", "extra-$idx"))
        }
    }

    private fun createCursor(notes: List<Note>): Bucket.ObjectCursor<Note> {
        val cursor = mock<Bucket.ObjectCursor<Note>>()
        var index = -1
        whenever(cursor.moveToNext()).thenAnswer {
            index++
            index < notes.size
        }
        whenever(cursor.getObject()).thenAnswer {
            notes[index]
        }
        return cursor
    }

    private companion object {
        const val OLD_TAG = "work"
        const val NEW_TAG = "office"
    }
}
