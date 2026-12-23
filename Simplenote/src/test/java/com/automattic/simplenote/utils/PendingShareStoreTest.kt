package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PendingShareStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private var now = 1_000_000L
    private lateinit var directory: File
    private lateinit var store: PendingShareStore

    @Before
    fun setUp() {
        directory = File(tempFolder.root, "shares")
        store = newStore()
    }

    @Test
    fun aShareIsStillThereAfterARestartUntilItIsRemoved() {
        assertTrue(store.add("Shared note"))
        now += 10_000L

        val share = newStore().all().single()
        assertEquals("Shared note", share.text)
        assertEquals(listOf(share), newStore().all())

        newStore().remove(share.noteKey)

        assertTrue(store.all().isEmpty())
        assertFalse(File(directory, share.noteKey).exists())
    }

    @Test
    fun aSecondShareDoesNotReplaceTheFirst() {
        store.add("First")
        now += 1L
        store.add("Second")

        assertEquals(listOf("First", "Second"), store.all().map { it.text })
        assertEquals(2, store.all().map { it.noteKey }.toSet().size)

        store.remove(store.all().first().noteKey)
        assertEquals(listOf("Second"), store.all().map { it.text })
    }

    @Test
    fun aShareIsKeptUpToTheExpirationBoundary() {
        store.add("Shared note")
        now += EXPIRATION_MILLIS

        assertEquals(listOf("Shared note"), store.all().map { it.text })
    }

    @Test
    fun anExpiredShareIsDeleted() {
        store.add("Stale share")
        now += EXPIRATION_MILLIS + 1L

        assertTrue(store.all().isEmpty())
        assertNoFiles()
    }

    @Test
    fun anExpiredShareIsReportedOnce() {
        store.add("Stale share")
        store.all()
        assertFalse(store.takeExpired())

        now += EXPIRATION_MILLIS + 1L
        store.all()

        assertTrue(store.takeExpired())
        assertFalse(store.takeExpired())
    }

    @Test
    fun aShareIsKeptWhenTheClockIsSetBackALittle() {
        store.add("Shared note")
        now -= 1L

        assertEquals(listOf("Shared note"), store.all().map { it.text })
    }

    @Test
    fun aShareFromTheFutureIsKeptOnlyUpToTheExpirationBoundary() {
        store.add("Future share")
        now -= EXPIRATION_MILLIS

        assertEquals(listOf("Future share"), store.all().map { it.text })

        now -= 1L

        assertTrue(store.all().isEmpty())
        assertNoFiles()
    }

    @Test
    fun clearDeletesEveryShare() {
        store.add("First")
        store.add("Second")
        store.clear()

        assertNoFiles()
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun corruptAndUnfinishedFilesAreDeletedAndTheOthersKept() {
        store.add("Shared note")
        val complete = File(directory, store.all().single().noteKey)
        File(directory, "corrupt").writeText("not-valid-json")
        complete.copyTo(File(directory, "unfinished.tmp"))

        assertEquals(listOf("Shared note"), store.all().map { it.text })
        assertEquals(listOf(complete), directory.listFiles().orEmpty().toList())
        assertFalse(store.takeExpired())
    }

    @Test
    fun addReportsThatTheShareCouldNotBeWritten() {
        directory.writeText("a file where the directory should be")

        assertFalse(store.add("Shared note"))
        assertTrue(store.all().isEmpty())
    }

    private fun newStore() = PendingShareStore(directory, clock = { now }, expirationMillis = EXPIRATION_MILLIS)

    private fun assertNoFiles() = assertEquals(emptyList<File>(), directory.listFiles().orEmpty().toList())

    private companion object {
        const val EXPIRATION_MILLIS = 60_000L
    }
}
