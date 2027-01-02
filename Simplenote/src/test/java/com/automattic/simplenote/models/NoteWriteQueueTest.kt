package com.automattic.simplenote.models

import com.simperium.client.Bucket
import com.simperium.client.RemoteChange
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Calendar

/**
 * Bucket.sync and Bucket.remove run on a pool with several threads, so two writes of one note can be stored in
 * reverse. These tests hold that pool and run its work in the order that loses data without the queue.
 */
class NoteWriteQueueTest {
    // A removal blocks its pool thread while Simperium still holds a save of the note.
    @get:Rule
    val timeout: Timeout = Timeout.seconds(20)

    private val fixture = NotesBucketFixture()
    private val bucket = fixture.bucket
    private val pool = fixture.pool

    @Test
    fun theNewerOfTwoSavesWinsWhenThePoolRunsTheNewestFirst() {
        fixture.addSyncedNote(KEY, "synced")

        save("first")
        save("second")
        pool.runAllNewestFirst()

        assertEquals("second", fixture.storedContent(KEY))
    }

    @Test
    fun aSaveMadeBetweenStoresStillWins() {
        fixture.addSyncedNote(KEY, "synced")

        save("first")
        save("second")
        pool.runNext()
        save("third")
        pool.runAllNewestFirst()

        assertEquals("third", fixture.storedContent(KEY))
    }

    @Test
    fun aSaveEqualToTheSyncedCopyDoesNotHoldBackTheNextOne() {
        fixture.addSyncedNote(KEY, "synced")

        // Simperium reports no save whose content equals the copy it last synced.
        save("synced")
        save("typed")
        pool.runAllNewestFirst()
        save("typed again")
        pool.runAllNewestFirst()

        assertEquals("typed again", fixture.storedContent(KEY))
    }

    @Test
    fun aDeletedNoteStaysDeletedWhenItsSavesAreStoredLate() {
        fixture.addSyncedNote(KEY, "synced")

        save("first")
        save("second")
        pool.runNext()
        bucket.get(KEY).delete()
        // Another pool thread removes the note before the second save is stored.
        pool.runNewest()
        pool.runAll()

        assertNull(fixture.storedContent(KEY))
    }

    @Test
    fun aSaveAfterADeleteDoesNotBringTheNoteBack() {
        fixture.addSyncedNote(KEY, "synced")
        val held = bucket.get(KEY)

        bucket.get(KEY).delete()
        pool.runAll()
        held.content = "typed after the delete"
        held.save()
        pool.runAll()

        assertNull(fixture.storedContent(KEY))
    }

    @Test
    fun aNoteThatCameBackAfterADeleteCanBeSaved() {
        fixture.addSyncedNote(KEY, "synced")
        bucket.get(KEY).delete()
        pool.runAll()

        // Another device restored it.
        fixture.addSyncedNote(KEY, "restored")
        save("typed")
        pool.runAll()

        assertEquals("typed", fixture.storedContent(KEY))
    }

    @Test
    fun aNoteCreatedAgainAfterADeleteIsStored() {
        fixture.addSyncedNote(KEY, "synced")
        bucket.get(KEY).delete()
        pool.runAll()

        create("created again")
        pool.runAll()

        assertEquals("created again", fixture.storedContent(KEY))
    }

    @Test
    fun aNoteCreatedAgainWhileItsDeleteWaitsIsStored() {
        fixture.addSyncedNote(KEY, "synced")
        save("typed")
        bucket.get(KEY).delete()

        create("created again")
        pool.runAll()

        assertEquals("created again", fixture.storedContent(KEY))
    }

    @Test
    fun readingADeletedNoteWhoseRowStillExistsDoesNotLetItBeSaved() {
        fixture.addSyncedNote(KEY, "synced")
        bucket.get(KEY).delete()

        save("typed after the delete")
        pool.runAll()

        assertNull(fixture.storedContent(KEY))
    }

    @Test
    fun aNoteThatCameBackWithoutItsSyncedCopyCanBeSaved() {
        fixture.addSyncedNote(KEY, "synced")
        val note = bucket.get(KEY)
        bucket.get(KEY).delete()
        pool.runAll()

        // Another device's edit brings the row back, then the server accepts the delete, which only removes the
        // synced copy.
        fixture.store.rows[KEY] = note.properties.toString()
        bucket.notifyOnNetworkChangeListeners(Bucket.ChangeType.MODIFY, KEY)
        fixture.ghosts.deleteGhost(bucket, KEY)
        note.content = "typed"
        note.save()
        pool.runAll()

        assertEquals("typed", fixture.storedContent(KEY))
    }

    @Test
    fun aDeleteMadeWhileASaveChecksTheNoteWins() {
        fixture.addSyncedNote(KEY, "synced")
        val note = bucket.get(KEY)
        bucket.get(KEY).delete()
        pool.runAll()
        // An index download stores the note again without reporting it.
        fixture.store.rows[KEY] = note.properties.toString()

        note.content = "typed"
        fixture.store.afterRead = {
            fixture.store.afterRead = {}
            note.delete()
        }
        note.save()
        pool.runAll()

        assertNull(fixture.storedContent(KEY))
    }

    @Test
    fun aRemoteChangeMergedIntoAStoredSaveIsReadBeforeTheSaveIsReported() {
        fixture.addSyncedNote(KEY, "synced")
        var tagsRead: List<String>? = null
        // Simperium stores a save, waits for the remote changes it is applying, and only then reports the save.
        whenever(fixture.channel.queueLocalChange(KEY)).thenAnswer {
            if (tagsRead == null) {
                bucket.applyRemoteChange(remoteTag("remote"))
                val note = bucket.getNewest(KEY)
                tagsRead = note.tags
                note.isPinned = true
                note.save()
            }
            null
        }

        save("typed")
        pool.runAll()

        val stored = bucket.get(KEY)
        assertEquals(listOf("remote"), tagsRead)
        assertEquals(listOf("remote"), stored.tags)
        assertEquals("typed", stored.content)
        assertTrue(stored.isPinned)
    }

    // The editor's listener can run first, and puts in the text of the save that waits.
    @Test
    fun aWaitingSaveIsNotTakenForStoredOnceTheEditorsTextIsInTheNote() {
        fixture.addSyncedNote(KEY, "synced")
        save("typed")
        val note = bucket.get(KEY)
        note.content = "typed"
        note.isTextFromEditor = true

        (bucket.schema as Note.Schema).writeQueue!!.onBeforeUpdateObject(bucket, note)

        assertEquals("typed", bucket.getUnstored(KEY)?.content)
    }

    private fun remoteTag(tag: String): RemoteChange {
        val replaceTags = JSONObject().put("o", "r").put("v", JSONArray(listOf(tag)))
        return RemoteChange(
            "another-device",
            KEY,
            JSONArray(listOf("change-id")),
            "change-version",
            1,
            2,
            RemoteChange.OPERATION_MODIFY,
            JSONObject().put(Note.TAGS_PROPERTY, replaceTags)
        )
    }

    @Test
    fun aRemoteDeleteDropsTheWaitingSave() {
        fixture.addSyncedNote(KEY, "synced")
        save("first")
        save("second")

        fixture.store.rows.remove(KEY)
        fixture.ghosts.deleteGhost(bucket, KEY)
        bucket.notifyOnNetworkChangeListeners(Bucket.ChangeType.REMOVE, KEY)
        pool.runNext()
        // Only the save already with the bucket ran.
        fixture.store.rows.remove(KEY)
        pool.runAll()

        assertNull(fixture.storedContent(KEY))
    }

    @Test
    fun aLogoutDropsTheWaitingSave() {
        fixture.addSyncedNote(KEY, "synced")
        save("first")
        save("second")

        bucket.reset()
        pool.runNext()
        // Only the save already with the bucket ran.
        fixture.store.rows.clear()
        pool.runAll()

        assertNull(fixture.storedContent(KEY))
    }

    @Test
    fun onlyChangesThatHaveToBeSyncedAreUnstoredChanges() {
        fixture.addSyncedNote(KEY, "synced")
        assertFalse(bucket.hasUnstoredChanges())

        save("synced")
        assertFalse(bucket.hasUnstoredChanges())

        save("typed")
        assertTrue(bucket.hasUnstoredChanges())

        pool.runAll()
        assertFalse(bucket.hasUnstoredChanges())

        bucket.get(KEY).delete()
        assertTrue(bucket.hasUnstoredChanges())

        pool.runAll()
        assertFalse(bucket.hasUnstoredChanges())
    }

    @Test
    fun changingANoteAfterSavingItDoesNotChangeWhatIsStoredOrReported() {
        fixture.addSyncedNote(KEY, "synced")
        val reported = ArrayList<String>()
        bucket.addOnSaveObjectListener { _, note -> reported.add(note.content) }
        val note = bucket.get(KEY)

        note.content = "saved"
        note.save()
        note.content = "still being typed"
        pool.runAll()

        assertEquals("saved", fixture.storedContent(KEY))
        assertEquals(listOf("saved"), reported)
    }

    @Test
    fun pinningOrTaggingANoteAfterSavingItDoesNotChangeWhatIsStored() {
        fixture.addSyncedNote(KEY, "synced")
        val note = bucket.get(KEY)
        note.isMarkdownEnabled = true
        note.save()
        note.isPinned = true
        note.tags = listOf("tag")

        pool.runAll()

        val stored = bucket.get(KEY)
        assertEquals("[\"markdown\"]", stored.getSystemTags().toString())
        assertEquals(emptyList<String>(), stored.tags)
    }

    @Test
    fun everyFieldOfANoteIsStored() {
        fixture.addSyncedNote(KEY, "synced")
        val note = bucket.get(KEY)
        note.content = "typed"
        note.tags = listOf("tag", "friend@example.com")
        note.isPinned = true
        note.isDeleted = true
        note.modificationDate = Calendar.getInstance()
        note.setProperty("unknown", JSONObject().put("kept", 1))
        note.save()
        pool.runAll()

        assertEquals(JSONObject(note.properties.toString()).toMap(), bucket.get(KEY).properties.toMap())
    }

    private fun JSONObject.toMap() = keys().asSequence().associateWith { get(it).toString() }

    @Test
    fun savesOfDifferentNotesDoNotWaitForEachOther() {
        fixture.addSyncedNote(KEY, "synced")
        fixture.addSyncedNote(OTHER_KEY, "other synced")

        save("typed")
        save("other typed", OTHER_KEY)
        // The newest task is the other note's save; the first note's is still held.
        pool.runNewest()

        assertEquals("other typed", fixture.storedContent(OTHER_KEY))
        assertEquals("synced", fixture.storedContent(KEY))
    }

    @Test
    fun aNoteOfABucketWithoutAQueueIsSavedDirectly() {
        val plainBucket = mock<Bucket<Note>>()
        val note = Note(KEY)
        note.setBucket(plainBucket)

        note.save()
        note.delete()

        verify(plainBucket).sync(note)
        verify(plainBucket).remove(note)
    }

    @Test
    fun aNoteLoadedBeforeResetIsNotSavedAfterReset() {
        fixture.addSyncedNote(KEY, "synced")
        val beforeReset = bucket.get(KEY)
        bucket.reset()

        beforeReset.content = "stale edit"
        beforeReset.save()
        pool.runAll()

        assertEquals(null, fixture.storedContent(KEY))
        assertEquals(null, bucket.getUnstored(KEY))
    }

    @Test
    fun aNoteCreatedAfterResetIsSavedNormally() {
        bucket.reset()

        create("after logout")
        pool.runAll()

        assertEquals("after logout", fixture.storedContent(KEY))
    }

    @Test
    fun aSaveIsCountedWhenItIsMadeAndNotAgainWhenItIsStored() {
        fixture.addSyncedNote(KEY, "synced")

        save("typed")
        save("typed more")
        assertEquals(2, bucket.savesToSync)

        pool.runAll()
        assertEquals(2, bucket.savesToSync)
    }

    @Test
    fun aSaveWithNothingToSyncIsNotCounted() {
        fixture.addSyncedNote(KEY, "synced")

        save("synced")

        assertEquals(0, bucket.savesToSync)
    }

    @Test
    fun emptyingTheBucketDoesNotLowerTheSaveCount() {
        fixture.addSyncedNote(KEY, "synced")
        save("typed")
        pool.runAll()

        bucket.reset()

        assertEquals(1, bucket.savesToSync)
    }

    private fun create(content: String) {
        val note = bucket.newObject(KEY)
        note.content = content
        note.save()
    }

    private fun save(content: String, key: String = KEY) {
        val note = bucket.get(key)
        note.content = content
        note.save()
    }

    companion object {
        private const val KEY = "note"
        private const val OTHER_KEY = "other-note"
    }
}
