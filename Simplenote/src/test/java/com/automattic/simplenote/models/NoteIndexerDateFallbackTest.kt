package com.automattic.simplenote.models

import com.simperium.client.BucketSchema.Index
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class NoteIndexerDateFallbackTest {
    private val indexer = NoteIndexer()

    @Test
    fun numericDatesKeepTheirOwnIndexes() {
        val indexes = index(CREATION_SECONDS, MODIFICATION_MILLIS)

        assertIndex(indexes, Note.CREATED_INDEX_NAME, CREATION_MILLIS)
        assertIndex(indexes, Note.MODIFIED_INDEX_NAME, MODIFICATION_MILLIS_LONG)
    }

    @Test
    fun creationDateFallsBackToModificationDate() {
        val indexes = index(null, MODIFICATION_MILLIS)

        assertIndex(indexes, Note.CREATED_INDEX_NAME, MODIFICATION_MILLIS_LONG)
        assertIndex(indexes, Note.MODIFIED_INDEX_NAME, MODIFICATION_MILLIS_LONG)
    }

    @Test
    fun modificationDateFallsBackToCreationDate() {
        val indexes = index(CREATION_SECONDS, null)

        assertIndex(indexes, Note.CREATED_INDEX_NAME, CREATION_MILLIS)
        assertIndex(indexes, Note.MODIFIED_INDEX_NAME, CREATION_MILLIS)
    }

    @Test
    fun missingDatesUseEpoch() {
        val indexes = index(null, null)

        assertIndex(indexes, Note.CREATED_INDEX_NAME, 0L)
        assertIndex(indexes, Note.MODIFIED_INDEX_NAME, 0L)
    }

    @Test
    fun malformedDatesFallBackToTheOtherNumericDate() {
        val invalidCreation = index("invalid", MODIFICATION_MILLIS)
        val invalidModification = index(CREATION_SECONDS, "invalid")

        assertIndex(invalidCreation, Note.CREATED_INDEX_NAME, MODIFICATION_MILLIS_LONG)
        assertIndex(invalidCreation, Note.MODIFIED_INDEX_NAME, MODIFICATION_MILLIS_LONG)
        assertIndex(invalidModification, Note.CREATED_INDEX_NAME, CREATION_MILLIS)
        assertIndex(invalidModification, Note.MODIFIED_INDEX_NAME, CREATION_MILLIS)
    }

    @Test
    fun malformedDatesUseEpochWithoutANumericFallback() {
        val indexes = index("invalid creation", "invalid modification")

        assertIndex(indexes, Note.CREATED_INDEX_NAME, 0L)
        assertIndex(indexes, Note.MODIFIED_INDEX_NAME, 0L)
    }

    private fun index(creationDate: Any?, modificationDate: Any?): List<Index> {
        val properties = JSONObject()
        if (creationDate != null) {
            properties.put(Note.CREATION_DATE_PROPERTY, creationDate)
        }
        if (modificationDate != null) {
            properties.put(Note.MODIFICATION_DATE_PROPERTY, modificationDate)
        }
        return indexer.index(Note("note", properties))
    }

    private fun assertIndex(indexes: List<Index>, name: String, expected: Long) {
        for (index in indexes) {
            if (index.name == name) {
                assertEquals(expected, index.value)
                return
            }
        }
        fail("Missing index: $name")
    }

    private companion object {
        const val CREATION_SECONDS = 1_379_018_823L
        const val CREATION_MILLIS = 1_379_018_823_000L
        const val MODIFICATION_MILLIS = 1_500_000_000_000.0
        const val MODIFICATION_MILLIS_LONG = 1_500_000_000_000L
    }
}
