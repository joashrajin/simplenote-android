package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.SimperiumCollaboratorsRepository
import com.automattic.simplenote.repositories.SimperiumTagsRepository
import com.automattic.simplenote.usecases.GetTagsUseCase
import com.automattic.simplenote.usecases.ValidateTagUseCase
import com.automattic.simplenote.viewmodels.NoteEditorViewModel
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Repeatable benchmark measuring main-thread execution time and main-thread Simperium bucket
 * calls (get / sync / newObject / tagsBucket.getObject) on a 10,000-word note with 20 tags.
 */
@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotePersistenceMainThreadBenchmarkTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private lateinit var application: Simplenote
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "benchmark-io-thread")
    }
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()

    private val tenThousandWordBody: String =
        (1..10_000).joinToString(" ") { "word$it" }
    private val twentyTags: List<String> =
        (1..20).map { "tag$it" }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
    }

    @After
    fun tearDown() {
        ioExecutor.shutdownNow()
    }

    @Test
    fun benchmarkMainThreadPersistenceFlows() {
        val mainThread = Looper.getMainLooper().thread

        // 1. Setup 10,000-word note with 20 tags in real Simperium bucket
        val notesBucket = application.mBuckets.notes
        val noteKey = "benchmark-note-10k"
        val secondNoteKey = "benchmark-note-second"
        val note = notesBucket.newObject(noteKey).apply {
            content = tenThousandWordBody
            tags = twentyTags
            save()
        }
        notesBucket.newObject(secondNoteKey).apply {
            content = "Second note"
            save()
        }

        // Launch NoteEditorActivity
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, noteKey)
        val controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val fragment = controller.get().supportFragmentManager.fragments
                .filterIsInstance<NoteEditorFragment>().firstOrNull()
            val editText = fragment?.let {
                ReflectionHelpers.getField<SimplenoteEditText?>(it, "mContentEditText")
            }
            if (editText?.text?.length == tenThousandWordBody.length) {
                break
            }
            Thread.sleep(10)
        }

        val fragment = controller.get().supportFragmentManager.fragments
            .filterIsInstance<NoteEditorFragment>().first()
        val editText = ReflectionHelpers.getField<SimplenoteEditText>(fragment, "mContentEditText")

        // Instrument bucket calls on main thread
        val mainGetCount = AtomicInteger(0)
        val mainSyncCount = AtomicInteger(0)
        val totalSyncCount = AtomicInteger(0)
        val spiedBucket: Bucket<Note> = spy(notesBucket)
        doAnswer { invocation ->
            if (Thread.currentThread() === mainThread) {
                mainGetCount.incrementAndGet()
            }
            notesBucket.get(invocation.getArgument(0))
        }.whenever(spiedBucket).get(any())
        doAnswer { invocation ->
            totalSyncCount.incrementAndGet()
            if (Thread.currentThread() === mainThread) {
                mainSyncCount.incrementAndGet()
            }
            notesBucket.sync(invocation.getArgument(0))
        }.whenever(spiedBucket).sync(any())

        ReflectionHelpers.setField(fragment, "mNotesBucket", spiedBucket)
        val loadedNote = ReflectionHelpers.getField<Note>(fragment, "mNote")
        loadedNote.bucket = spiedBucket

        // --- Benchmark 1: onPause() ---
        editText.setText("$tenThousandWordBody editedOnPause")
        shadowOf(Looper.getMainLooper()).idle()
        mainGetCount.set(0)
        mainSyncCount.set(0)
        totalSyncCount.set(0)

        val pauseStart = System.nanoTime()
        fragment.onPause()
        val pauseElapsedMs = (System.nanoTime() - pauseStart) / 1_000_000.0
        shadowOf(Looper.getMainLooper()).idle()
        val pauseMainGets = mainGetCount.get()
        val pauseMainSyncs = mainSyncCount.get()

        // --- Benchmark 2: setNote() ---
        fragment.onResume()
        editText.setText("$tenThousandWordBody editedBeforeSwitch")
        shadowOf(Looper.getMainLooper()).idle()
        mainGetCount.set(0)
        mainSyncCount.set(0)

        val setNoteStart = System.nanoTime()
        fragment.setNote(secondNoteKey, null)
        val setNoteElapsedMs = (System.nanoTime() - setNoteStart) / 1_000_000.0
        val setNoteMainGets = mainGetCount.get()
        val setNoteMainSyncs = mainSyncCount.get()

        controller.pause().stop().destroy()

        // --- Benchmark 3: SimperiumCollaboratorsRepository.addCollaborator() ---
        val collabMainGets = AtomicInteger(0)
        val collabMainSyncs = AtomicInteger(0)
        val collabBucket = mock<Bucket<Note>>()
        val collabNote = Note("collab-note").apply {
            content = tenThousandWordBody
            tags = twentyTags
            bucket = collabBucket
        }
        whenever(collabBucket.get(any())).thenAnswer {
            if (Thread.currentThread() === mainThread) collabMainGets.incrementAndGet()
            collabNote
        }
        whenever(collabBucket.sync(any())).thenAnswer {
            if (Thread.currentThread() === mainThread) collabMainSyncs.incrementAndGet()
            Unit
        }
        val collabRepo = SimperiumCollaboratorsRepository(collabBucket, ioDispatcher)

        val collabStart = System.nanoTime()
        runBlocking(Dispatchers.Unconfined) {
            collabRepo.addCollaborator("collab-note", "collab@example.com")
        }
        val collabElapsedMs = (System.nanoTime() - collabStart) / 1_000_000.0

        // --- Benchmark 4: NoteEditorViewModel.addTag() ---
        val tagMainGets = AtomicInteger(0)
        val tagMainSyncs = AtomicInteger(0)
        val mockTagsBucket = mock<Bucket<Tag>>()
        whenever(mockTagsBucket.getObject(any())).thenAnswer {
            if (Thread.currentThread() === mainThread) tagMainGets.incrementAndGet()
            throw BucketObjectMissingException()
        }
        val tagNoteBucket = mock<Bucket<Note>>()
        whenever(tagNoteBucket.sync(any())).thenAnswer {
            if (Thread.currentThread() === mainThread) tagMainSyncs.incrementAndGet()
            Unit
        }
        val tagNote = Note("tag-note").apply {
            content = tenThousandWordBody
            tags = twentyTags
            bucket = tagNoteBucket
        }
        val tagsRepo = SimperiumTagsRepository(mockTagsBucket, tagNoteBucket, ioDispatcher)
        val getTagsUseCase = GetTagsUseCase(tagsRepo, collabRepo)
        val validateTagUseCase = ValidateTagUseCase(tagsRepo, collabRepo)
        val editorViewModel = NoteEditorViewModel(getTagsUseCase, validateTagUseCase, tagsRepo, ioDispatcher)

        val tagStart = System.nanoTime()
        editorViewModel.addTag("newtag", tagNote)
        val tagElapsedMs = (System.nanoTime() - tagStart) / 1_000_000.0
        ioExecutor.submit {}.get()

        println(
            """
            |=== BENCHMARK RESULTS (10,000-word note, 20 tags) ===
            |onPause:        mainTime=${"%.2f".format(pauseElapsedMs)}ms, mainGets=$pauseMainGets, mainSyncs=$pauseMainSyncs
            |setNote:        mainTime=${"%.2f".format(setNoteElapsedMs)}ms, mainGets=$setNoteMainGets, mainSyncs=$setNoteMainSyncs
            |addCollaborator:mainTime=${"%.2f".format(collabElapsedMs)}ms, mainGets=${collabMainGets.get()}, mainSyncs=${collabMainSyncs.get()}
            |addTag:         mainTime=${"%.2f".format(tagElapsedMs)}ms, mainTagGets=${tagMainGets.get()}, mainNoteSyncs=${tagMainSyncs.get()}
            |=====================================================
            """.trimMargin()
        )

        assertEquals("onPause must perform zero main-thread bucket.get calls", 0, pauseMainGets)
        assertEquals("onPause must perform zero main-thread bucket.sync calls", 0, pauseMainSyncs)
        assertEquals("setNote must perform zero main-thread bucket.get calls", 0, setNoteMainGets)
        assertEquals("setNote must perform zero main-thread bucket.sync calls", 0, setNoteMainSyncs)
        assertEquals("addCollaborator must perform zero main-thread bucket.get calls", 0, collabMainGets.get())
        assertEquals("addCollaborator must perform zero main-thread bucket.sync calls", 0, collabMainSyncs.get())
        assertEquals("addTag must perform zero main-thread tagsBucket.getObject calls", 0, tagMainGets.get())
        assertEquals("addTag must perform zero main-thread note.save calls", 0, tagMainSyncs.get())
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
