package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PendingShareStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun saveAndConsumeReturnsPayloadOnceAndDeletesFile() {
        var now = 1_000_000L
        val file = File(tempFolder.root, "pending_share.json")
        val store = PendingShareStore(file, clock = { now }, expirationMillis = 60_000L)
        val payload = SharePayload(content = "Shared note", isVoiceShare = false)

        store.save(payload)
        now += 10_000L

        assertEquals(payload, store.consume())
        assertFalse(file.exists())
        assertNull(store.consume())
    }

    @Test
    fun consumePreservesVoiceShareFlagAtExpirationBoundary() {
        var now = 1_000_000L
        val file = File(tempFolder.root, "pending_share.json")
        val store = PendingShareStore(file, clock = { now }, expirationMillis = 60_000L)
        val payload = SharePayload(content = "Voice memo", isVoiceShare = true)

        store.save(payload)
        now += 60_000L

        assertEquals(payload, store.consume())
    }

    @Test
    fun consumeReturnsNullAndClearsFileAfterExpiration() {
        var now = 1_000_000L
        val file = File(tempFolder.root, "pending_share.json")
        val store = PendingShareStore(file, clock = { now }, expirationMillis = 60_000L)

        store.save(SharePayload(content = "Stale share", isVoiceShare = false))
        now += 60_001L

        assertNull(store.consume())
        assertFalse(file.exists())
    }

    @Test
    fun consumeReturnsNullOnNegativeClockSkew() {
        var now = 1_000_000L
        val file = File(tempFolder.root, "pending_share.json")
        val store = PendingShareStore(file, clock = { now }, expirationMillis = 60_000L)

        store.save(SharePayload(content = "Future share", isVoiceShare = false))
        now -= 1L

        assertNull(store.consume())
        assertFalse(file.exists())
    }

    @Test
    fun clearRemovesStagedPayload() {
        val file = File(tempFolder.root, "pending_share.json")
        val store = PendingShareStore(file, clock = { 1_000L }, expirationMillis = 60_000L)

        store.save(SharePayload(content = "Canceled login share", isVoiceShare = false))
        store.clear()

        assertFalse(file.exists())
        assertNull(store.consume())
    }

    @Test
    fun corruptFileReturnsNullAndIsDeleted() {
        val file = File(tempFolder.root, "pending_share.json")
        file.writeText("not-valid-json")
        val store = PendingShareStore(file, clock = { 1_000L }, expirationMillis = 60_000L)

        assertNull(store.consume())
        assertFalse(file.exists())
    }
}
