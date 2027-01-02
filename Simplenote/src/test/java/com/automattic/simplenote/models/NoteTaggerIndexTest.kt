package com.automattic.simplenote.models

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import com.simperium.client.Bucket
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoteTaggerIndexTest {
    private lateinit var database: SQLiteDatabase
    private lateinit var fixture: NotesBucketFixture
    private lateinit var spyNotesBucket: Bucket<Note>
    private lateinit var tagsBucket: Bucket<Tag>
    private lateinit var noteTagger: NoteTagger

    @Before
    fun setUp() {
        database = SQLiteDatabase.create(null)
        fixture = NotesBucketFixture(database = database)
        spyNotesBucket = spy(fixture.bucket)
        tagsBucket = mock()
        noteTagger = NoteTagger(tagsBucket)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun burstOf100RemoteTaggedInsertsAndModifiesReadsIndexesWithZeroGetObjectCalls() {
        val initialNotes = (0 until 100).map { index ->
            val key = "note-$index"
            fixture.addSyncedNote(key, "Body $index") {
                tags = listOf("tag-${index % 5}")
            }
            Note(key).apply { tags = listOf("tag-${index % 5}") }
        }

        for (index in 0 until 100) {
            noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.INSERT, "note-$index")
        }

        verify(tagsBucket, times(100)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
        verify(spyNotesBucket, never()).getObject(any())

        clearInvocations(tagsBucket, spyNotesBucket)

        // Modify all 100 notes: first 50 change tags, last 50 change content only.
        for (index in 0 until 100) {
            val key = "note-$index"
            val before = initialNotes[index]
            noteTagger.onBeforeUpdateObject(spyNotesBucket, before)
            val updatedTags = if (index < 50) listOf("tag-updated") else before.tags
            fixture.addSyncedNote(key, "Updated body $index") {
                tags = updatedTags
            }
            noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.MODIFY, key)
        }

        verify(tagsBucket, times(50)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
        verify(spyNotesBucket, never()).getObject(any())
    }

    @Test
    fun untaggedInsertAndEmptyTagStringDoNotRefreshTagObservers() {
        fixture.addSyncedNote("untagged", "No tags") {
            tags = emptyList()
        }
        fixture.addSyncedNote("empty-tag", "Blank tag") {
            tags = listOf("")
        }

        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.INSERT, "untagged")
        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.INSERT, "empty-tag")

        verifyNoInteractions(tagsBucket)
        verify(spyNotesBucket, never()).getObject(any())
    }

    @Test
    fun tagOrderAndDuplicatesDoNotRefreshTagObserversOnSqliteIndex() {
        val before = Note("note-order").apply {
            tags = listOf("alpha", "", "beta", "alpha")
        }
        noteTagger.onBeforeUpdateObject(spyNotesBucket, before)
        fixture.addSyncedNote("note-order", "Same tag set") {
            tags = listOf("beta", "alpha")
        }

        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.MODIFY, "note-order")

        verifyNoInteractions(tagsBucket)
        verify(spyNotesBucket, never()).getObject(any())
    }

    @Test
    fun tagRemovalToEmptySetRefreshesWhileMissingNoteDoesNot() {
        val before = Note("note-cleared").apply { tags = listOf("alpha") }
        noteTagger.onBeforeUpdateObject(spyNotesBucket, before)
        fixture.addSyncedNote("note-cleared", "Cleared tags") {
            tags = emptyList()
        }

        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.MODIFY, "note-cleared")
        verify(tagsBucket, times(1)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)

        clearInvocations(tagsBucket)
        val missingBefore = Note("note-missing").apply { tags = listOf("alpha") }
        noteTagger.onBeforeUpdateObject(spyNotesBucket, missingBefore)
        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.MODIFY, "note-missing")

        verifyNoInteractions(tagsBucket)
        verify(spyNotesBucket, never()).getObject(any())
    }

    @Test
    fun aFailingIndexReadLeavesTheTagObserversAlone() {
        fixture.addSyncedNote("note", "Tagged") { tags = listOf("alpha") }
        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.INSERT, "note")
        clearInvocations(tagsBucket)
        noteTagger.onBeforeUpdateObject(spyNotesBucket, Note("note").apply { tags = listOf("beta") })
        database.execSQL("DROP TABLE indexes")

        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.MODIFY, "note")
        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.INSERT, "note")

        verifyNoInteractions(tagsBucket)
    }

    @Test
    fun removeAndResetSemanticsArePreservedOnSqliteBucket() {
        val before = Note("note-reset").apply { tags = listOf("alpha") }
        noteTagger.onBeforeUpdateObject(spyNotesBucket, before)
        fixture.addSyncedNote("note-reset", "Changed") {
            tags = listOf("beta")
        }

        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.RESET, null)
        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.MODIFY, "note-reset")
        verifyNoInteractions(tagsBucket)

        noteTagger.onNetworkChange(spyNotesBucket, Bucket.ChangeType.REMOVE, "note-reset")
        verify(tagsBucket, times(1)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
        verify(spyNotesBucket, never()).getObject(any())
    }

    @Test
    fun fallsBackToGetObjectWhenNoSqliteDatabaseBacksBucket() {
        val memoryFixture = NotesBucketFixture(database = null)
        val memoryBucket = spy(memoryFixture.bucket)
        val memoryTagger = NoteTagger(tagsBucket)

        memoryFixture.addSyncedNote("mem-insert", "Body") {
            tags = listOf("alpha")
        }
        memoryTagger.onNetworkChange(memoryBucket, Bucket.ChangeType.INSERT, "mem-insert")

        verify(tagsBucket, times(1)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
        verify(memoryBucket, times(1)).getObject("mem-insert")

        val before = Note("mem-modify").apply { tags = listOf("alpha") }
        memoryTagger.onBeforeUpdateObject(memoryBucket, before)
        memoryFixture.addSyncedNote("mem-modify", "Body") {
            tags = listOf("beta")
        }
        memoryTagger.onNetworkChange(memoryBucket, Bucket.ChangeType.MODIFY, "mem-modify")

        verify(tagsBucket, times(2)).notifyOnNetworkChangeListeners(Bucket.ChangeType.INDEX)
        verify(memoryBucket, times(1)).getObject("mem-modify")
    }
}
