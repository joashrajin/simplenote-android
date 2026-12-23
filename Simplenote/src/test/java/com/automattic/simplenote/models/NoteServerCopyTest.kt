package com.automattic.simplenote.models

import com.simperium.client.Ghost
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteServerCopyTest {
    private val fixture = NotesBucketFixture()

    @Test
    fun theDefaultsFilledInOnReadingAreNotADifferenceFromTheServer() {
        fixture.addSyncedNote("note", "Train notes")
        // As a client that leaves out what it has no value for stores it.
        val sparse = JSONObject().put(Note.CONTENT_PROPERTY, "Train notes")
        fixture.store.rows["note"] = sparse.toString()
        fixture.ghosts.saveGhost(fixture.bucket, Ghost("note", 1, JSONObject(sparse.toString())))

        val note = fixture.bucket.get("note")
        assertTrue(note.isModified)
        assertFalse(note.differsFromServer())

        note.content = "Bus notes"
        assertTrue(note.differsFromServer())
    }

    @Test
    fun aNoteTheServerHasNeverHadDiffersFromIt() {
        assertTrue(fixture.bucket.newObject("new").differsFromServer())
    }
}
