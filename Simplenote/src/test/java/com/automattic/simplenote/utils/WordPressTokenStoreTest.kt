package com.automattic.simplenote.utils

import android.content.SharedPreferences
import com.automattic.simplenote.utils.WordPressTokenStore.Companion.LEGACY_TOKEN_KEY
import com.automattic.simplenote.utils.WordPressTokenStore.Companion.MIGRATION_COMPLETE_KEY
import com.automattic.simplenote.utils.WordPressTokenStore.Companion.TOKEN_KEY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyString
import org.mockito.InOrder
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class WordPressTokenStoreTest {
    private lateinit var preferences: SharedPreferences
    private lateinit var legacyPreferences: SharedPreferences
    private lateinit var editor: SharedPreferences.Editor
    private lateinit var legacyEditor: SharedPreferences.Editor
    private lateinit var store: WordPressTokenStore

    @Before
    fun setUp() {
        preferences = mock(SharedPreferences::class.java)
        legacyPreferences = mock(SharedPreferences::class.java)
        editor = mock(SharedPreferences.Editor::class.java)
        legacyEditor = mock(SharedPreferences.Editor::class.java)

        `when`(preferences.edit()).thenReturn(editor)
        `when`(legacyPreferences.edit()).thenReturn(legacyEditor)
        `when`(editor.putBoolean(anyString(), anyBoolean())).thenReturn(editor)
        `when`(editor.putString(anyString(), anyString())).thenReturn(editor)
        `when`(editor.remove(anyString())).thenReturn(editor)
        `when`(legacyEditor.remove(anyString())).thenReturn(legacyEditor)
        `when`(editor.commit()).thenReturn(true)
        `when`(legacyEditor.commit()).thenReturn(true)

        store = WordPressTokenStore(preferences, legacyPreferences)
    }

    @Test
    fun getTokenMigratesLegacyTokenBeforeDeletingIt() {
        setStoredState("", false, "legacy-token")

        assertEquals("legacy-token", store.getToken())

        val order: InOrder = inOrder(editor, legacyPreferences, legacyEditor)
        order.verify(editor).putString(TOKEN_KEY, "legacy-token")
        order.verify(editor).putBoolean(MIGRATION_COMPLETE_KEY, true)
        order.verify(editor).commit()
        order.verify(legacyPreferences).edit()
        order.verify(legacyEditor).remove(LEGACY_TOKEN_KEY)
        order.verify(legacyEditor).commit()
    }

    @Test
    fun getTokenKeepsLegacyTokenWhenDedicatedWriteFails() {
        setStoredState("", false, "legacy-token")
        `when`(editor.commit()).thenReturn(false)

        assertEquals("legacy-token", store.getToken())

        verify(legacyPreferences, never()).edit()
    }

    @Test
    fun getTokenRetriesFailedInMemoryMigrationBeforeDeletingLegacyToken() {
        val state = configureFailedCommitState()

        assertEquals("legacy-token", store.getToken())
        assertFalse(state.migrationPersisted.get())
        assertTrue(state.legacyTokenPresent.get())

        assertEquals("legacy-token", store.getToken())
        assertEquals("legacy-token", state.persistedToken.get())
        assertTrue(state.migrationPersisted.get())
        assertFalse(state.legacyTokenPresent.get())
    }

    @Test
    fun getTokenDoesNotReimportLegacyTokenAfterMigration() {
        setStoredState("", true, "legacy-token")

        assertEquals("", store.getToken())

        verify(editor, never()).putString(TOKEN_KEY, "legacy-token")
        verify(legacyEditor).remove(LEGACY_TOKEN_KEY)
    }

    @Test
    fun getTokenPrefersDedicatedToken() {
        setStoredState("new-token", false, "legacy-token")

        assertEquals("new-token", store.getToken())

        verify(editor).putString(TOKEN_KEY, "new-token")
        verify(editor).putBoolean(MIGRATION_COMPLETE_KEY, true)
        verify(legacyEditor).remove(LEGACY_TOKEN_KEY)
    }

    @Test
    fun setTokenCommitsDedicatedTokenBeforeDeletingLegacyToken() {
        `when`(legacyPreferences.contains(LEGACY_TOKEN_KEY)).thenReturn(true)

        assertTrue(store.setToken("new-token"))

        val order: InOrder = inOrder(editor, legacyPreferences, legacyEditor)
        order.verify(editor).putString(TOKEN_KEY, "new-token")
        order.verify(editor).putBoolean(MIGRATION_COMPLETE_KEY, true)
        order.verify(editor).commit()
        order.verify(legacyPreferences).edit()
        order.verify(legacyEditor).remove(LEGACY_TOKEN_KEY)
        order.verify(legacyEditor).commit()
    }

    @Test
    fun setTokenKeepsLegacyTokenWhenDedicatedWriteFails() {
        `when`(legacyPreferences.contains(LEGACY_TOKEN_KEY)).thenReturn(true)
        `when`(editor.commit()).thenReturn(false)

        assertFalse(store.setToken("new-token"))

        verify(legacyPreferences, never()).edit()
    }

    @Test
    fun setTokenSucceedsWhenOnlyLegacyDeletionFails() {
        `when`(legacyPreferences.contains(LEGACY_TOKEN_KEY)).thenReturn(true)
        `when`(legacyEditor.commit()).thenReturn(false)

        assertTrue(store.setToken("new-token"))

        verify(editor).putString(TOKEN_KEY, "new-token")
        verify(editor).putBoolean(MIGRATION_COMPLETE_KEY, true)
        verify(legacyEditor).remove(LEGACY_TOKEN_KEY)
        verify(legacyEditor).commit()
    }

    @Test
    fun clearTokenCommitsTombstoneBeforeDeletingLegacyToken() {
        `when`(legacyPreferences.contains(LEGACY_TOKEN_KEY)).thenReturn(true)

        assertTrue(store.clearToken())

        val order: InOrder = inOrder(editor, legacyPreferences, legacyEditor)
        order.verify(editor).remove(TOKEN_KEY)
        order.verify(editor).putBoolean(MIGRATION_COMPLETE_KEY, true)
        order.verify(editor).commit()
        order.verify(legacyPreferences).edit()
        order.verify(legacyEditor).remove(LEGACY_TOKEN_KEY)
        order.verify(legacyEditor).commit()
    }

    @Test
    fun clearTokenAttemptsLegacyDeletionWhenTombstoneWriteFails() {
        `when`(legacyPreferences.contains(LEGACY_TOKEN_KEY)).thenReturn(true)
        `when`(editor.commit()).thenReturn(false)

        assertFalse(store.clearToken())

        verify(editor).remove(TOKEN_KEY)
        verify(editor).putBoolean(MIGRATION_COMPLETE_KEY, true)
        verify(editor).commit()
        verify(legacyEditor).remove(LEGACY_TOKEN_KEY)
        verify(legacyEditor).commit()
    }

    @Test
    fun tombstonePreventsLegacyTokenReimportWhenDeletionFails() {
        val migrationComplete = AtomicBoolean()
        `when`(preferences.getString(TOKEN_KEY, "")).thenReturn("")
        `when`(preferences.getBoolean(MIGRATION_COMPLETE_KEY, false)).thenAnswer {
            migrationComplete.get()
        }
        `when`(editor.putBoolean(MIGRATION_COMPLETE_KEY, true)).thenAnswer {
            migrationComplete.set(true)
            editor
        }
        `when`(legacyPreferences.getString(LEGACY_TOKEN_KEY, "")).thenReturn("legacy-token")
        `when`(legacyPreferences.contains(LEGACY_TOKEN_KEY)).thenReturn(true)
        `when`(legacyEditor.commit()).thenReturn(false, true)

        assertFalse(store.clearToken())
        assertTrue(migrationComplete.get())

        clearInvocations(editor, legacyPreferences, legacyEditor)

        assertEquals("", store.getToken())

        verify(editor, never()).putString(TOKEN_KEY, "legacy-token")
        verify(legacyEditor).remove(LEGACY_TOKEN_KEY)
        verify(legacyEditor).commit()
    }

    @Test(timeout = 10_000)
    fun clearTokenWaitsForConcurrentLegacyMigration() {
        setStoredState("", false, "legacy-token")
        val migrationReadLegacy = CountDownLatch(1)
        val continueMigration = CountDownLatch(1)
        val migratedToken = AtomicReference<String>()
        val clearedToken = AtomicReference<Boolean>()
        val threadFailure = AtomicReference<Throwable>()
        `when`(legacyPreferences.getString(LEGACY_TOKEN_KEY, "")).thenAnswer {
            migrationReadLegacy.countDown()
            if (!continueMigration.await(5, TimeUnit.SECONDS)) {
                throw AssertionError("Timed out waiting to continue token migration")
            }
            "legacy-token"
        }

        val secondPreferences = mock(SharedPreferences::class.java)
        val secondLegacyPreferences = mock(SharedPreferences::class.java)
        val secondEditor = mock(SharedPreferences.Editor::class.java)
        `when`(secondPreferences.edit()).thenReturn(secondEditor)
        `when`(secondEditor.remove(anyString())).thenReturn(secondEditor)
        `when`(secondEditor.putBoolean(anyString(), anyBoolean())).thenReturn(secondEditor)
        `when`(secondEditor.commit()).thenReturn(true)
        val secondStore = WordPressTokenStore(secondPreferences, secondLegacyPreferences)
        val migrationThread = Thread({
            try {
                migratedToken.set(store.getToken())
            } catch (throwable: Throwable) {
                threadFailure.compareAndSet(null, throwable)
            }
        }, "wordpress-token-migration")
        val clearThread = Thread({
            try {
                clearedToken.set(secondStore.clearToken())
            } catch (throwable: Throwable) {
                threadFailure.compareAndSet(null, throwable)
            }
        }, "wordpress-token-clear")

        migrationThread.start()
        assertTrue(migrationReadLegacy.await(5, TimeUnit.SECONDS))
        clearThread.start()
        try {
            assertEquals(Thread.State.BLOCKED, waitForBlockedOrTerminated(clearThread))
        } finally {
            continueMigration.countDown()
        }

        migrationThread.join(5_000)
        clearThread.join(5_000)
        assertFalse(migrationThread.isAlive)
        assertFalse(clearThread.isAlive)
        assertNull(threadFailure.get())
        assertEquals("legacy-token", migratedToken.get())
        assertEquals(Boolean.TRUE, clearedToken.get())
    }

    @Test
    fun prepareForBackupFailsWhenLegacyTokenCannotBeDeleted() {
        setStoredState("", false, "legacy-token")
        `when`(legacyEditor.commit()).thenReturn(false)

        assertFalse(store.prepareForBackup())
    }

    @Test
    fun prepareForBackupKeepsLegacyTokenWhenDedicatedWriteFails() {
        setStoredState("", false, "legacy-token")
        `when`(editor.commit()).thenReturn(false)

        assertFalse(store.prepareForBackup())

        verify(legacyPreferences, never()).edit()
    }

    @Test
    fun prepareForBackupRetriesFailedInMemoryMigrationBeforeDeletingLegacyToken() {
        val state = configureFailedCommitState()

        assertEquals("legacy-token", store.getToken())
        assertFalse(state.migrationPersisted.get())
        assertTrue(state.legacyTokenPresent.get())

        assertTrue(store.prepareForBackup())
        assertEquals("legacy-token", state.persistedToken.get())
        assertTrue(state.migrationPersisted.get())
        assertFalse(state.legacyTokenPresent.get())
    }

    @Test
    fun prepareForBackupFailsWhenTombstonedLegacyTokenCannotBeDeleted() {
        setStoredState("", true, "legacy-token")
        `when`(legacyEditor.commit()).thenReturn(false)

        assertFalse(store.prepareForBackup())
    }

    @Test
    fun getTokenScrubsMalformedLegacyValue() {
        `when`(preferences.getString(TOKEN_KEY, "")).thenReturn("")
        `when`(preferences.getBoolean(MIGRATION_COMPLETE_KEY, false)).thenReturn(false)
        `when`(legacyPreferences.getString(LEGACY_TOKEN_KEY, "")).thenThrow(ClassCastException::class.java)
        `when`(legacyPreferences.contains(LEGACY_TOKEN_KEY)).thenReturn(true)

        assertEquals("", store.getToken())

        verify(editor).putBoolean(MIGRATION_COMPLETE_KEY, true)
        verify(legacyEditor).remove(LEGACY_TOKEN_KEY)
    }

    @Test
    fun setTokenWithNullOrEmptyClearsStoredTokenAndLegacyToken() {
        setStoredState("existing-token", true, "legacy-token")

        assertTrue(store.setToken(null))

        verify(editor).remove(TOKEN_KEY)
        verify(editor).putBoolean(MIGRATION_COMPLETE_KEY, true)
        verify(legacyEditor).remove(LEGACY_TOKEN_KEY)

        clearInvocations(editor, legacyEditor)

        assertTrue(store.setToken(""))

        verify(editor).remove(TOKEN_KEY)
        verify(legacyEditor).remove(LEGACY_TOKEN_KEY)
    }

    @Test
    fun clearTokenWithRetryRetriesOnceAfterFailedCommit() {
        setStoredState("existing-token", true, "legacy-token")
        `when`(editor.commit()).thenReturn(false).thenReturn(true)

        assertTrue(store.clearTokenWithRetry())

        verify(editor, times(2)).commit()
    }

    private fun setStoredState(token: String, migrationComplete: Boolean, legacyToken: String) {
        `when`(preferences.getString(TOKEN_KEY, "")).thenReturn(token)
        `when`(preferences.getBoolean(MIGRATION_COMPLETE_KEY, false)).thenReturn(migrationComplete)
        `when`(legacyPreferences.getString(LEGACY_TOKEN_KEY, "")).thenReturn(legacyToken)
        `when`(legacyPreferences.contains(LEGACY_TOKEN_KEY)).thenReturn(true)
    }

    private fun configureFailedCommitState(): FailedCommitState {
        val state = FailedCommitState()
        val inMemoryToken = AtomicReference("")
        val inMemoryMigrationComplete = AtomicBoolean()
        val commitCount = AtomicInteger()

        `when`(preferences.getString(TOKEN_KEY, "")).thenAnswer { inMemoryToken.get() }
        `when`(preferences.getBoolean(MIGRATION_COMPLETE_KEY, false)).thenAnswer {
            inMemoryMigrationComplete.get()
        }
        `when`(editor.putString(TOKEN_KEY, "legacy-token")).thenAnswer {
            inMemoryToken.set("legacy-token")
            editor
        }
        `when`(editor.putBoolean(MIGRATION_COMPLETE_KEY, true)).thenAnswer {
            inMemoryMigrationComplete.set(true)
            editor
        }
        `when`(editor.commit()).thenAnswer {
            if (commitCount.getAndIncrement() == 0) {
                return@thenAnswer false
            }

            state.persistedToken.set(inMemoryToken.get())
            state.migrationPersisted.set(inMemoryMigrationComplete.get())
            true
        }
        `when`(legacyPreferences.getString(LEGACY_TOKEN_KEY, "")).thenAnswer {
            if (state.legacyTokenPresent.get()) "legacy-token" else ""
        }
        `when`(legacyPreferences.contains(LEGACY_TOKEN_KEY)).thenAnswer {
            state.legacyTokenPresent.get()
        }
        `when`(legacyEditor.commit()).thenAnswer {
            state.legacyTokenPresent.set(false)
            true
        }

        return state
    }

    private class FailedCommitState {
        val legacyTokenPresent = AtomicBoolean(true)
        val migrationPersisted = AtomicBoolean()
        val persistedToken = AtomicReference("")
    }

    private fun waitForBlockedOrTerminated(thread: Thread): Thread.State {
        val timeout = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var state = thread.state
        while (state != Thread.State.BLOCKED && state != Thread.State.TERMINATED && System.nanoTime() < timeout) {
            Thread.yield()
            state = thread.state
        }
        return state
    }
}
