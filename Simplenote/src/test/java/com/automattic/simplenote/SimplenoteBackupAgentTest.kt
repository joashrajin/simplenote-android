package com.automattic.simplenote

import android.app.Application
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WordPressTokenStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.kotlin.any
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.wordpress.passcodelock.PasscodePreferenceStore
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteBackupAgentTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var defaultPrefs: SharedPreferences
    private lateinit var dedicatedPrefs: SharedPreferences
    private lateinit var originalTokenProvider: (Context) -> WordPressTokenStore

    @Before
    fun setUp() {
        defaultPrefs = PreferenceManager.getDefaultSharedPreferences(application)
        dedicatedPrefs = application.getSharedPreferences(
            PasscodePreferenceStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        defaultPrefs.edit().clear().commit()
        dedicatedPrefs.edit().clear().commit()
        application.getSharedPreferences(
            WordPressTokenStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        ).edit().clear().commit()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        ShadowLog.clear()
        originalTokenProvider = WordPressTokenStore.provider
    }

    @After
    fun tearDown() {
        WordPressTokenStore.provider = originalTokenProvider
        PasscodePreferenceStore.resetPendingCleanupForTesting()
    }

    @Test
    fun onBackupAndRestoreLeavePreferencesUntouched() {
        defaultPrefs.edit().putString(PrefUtils.PREF_WP_TOKEN, "wp-token").commit()

        val agent = TestBackupAgent(application)
        agent.onBackup(mock<ParcelFileDescriptor>(), mock<BackupDataOutput>(), mock<ParcelFileDescriptor>())
        agent.onRestore(mock<BackupDataInput>(), 1, mock<ParcelFileDescriptor>())

        assertTrue(defaultPrefs.contains(PrefUtils.PREF_WP_TOKEN))
    }

    @Test
    fun onFullBackupSucceedsWhenBothStoresPrepareCleanly() {
        val agent = TestBackupAgent(application)
        agent.onFullBackup(mock<FullBackupDataOutput>())
    }

    @Test
    fun onFullBackupThrowsWhenTokenStoreCannotBePrepared() {
        WordPressTokenStore.provider = { failingTokenStore() }

        val agent = TestBackupAgent(application)
        try {
            agent.onFullBackup(mock<FullBackupDataOutput>())
            fail("Expected IOException when the WordPress token cannot be scrubbed")
        } catch (expected: IOException) {
            assertEquals("Unable to scrub sensitive preferences before backup", expected.message)
        }
    }

    @Test
    fun onRestoreFinishedLogsErrorWhenTokenClearFails() {
        WordPressTokenStore.provider = { failingTokenStore() }

        TestBackupAgent(application).onRestoreFinished()

        val errors = ShadowLog.getLogsForTag(TAG).filter { it.type == Log.ERROR }
        assertEquals(1, errors.size)
        assertEquals("Unable to clear the restored WordPress token", errors[0].msg)
    }

    @Test
    fun onRestoreFinishedDropsAChoiceThatWaitedForTheServer() {
        defaultPrefs.edit().putBoolean(PrefUtils.PREF_ANALYTICS, false)
            .putBoolean(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED, true).commit()

        TestBackupAgent(application).onRestoreFinished()

        assertFalse(defaultPrefs.contains(PrefUtils.PREF_ANALYTICS_UNACKNOWLEDGED))
        assertTrue(defaultPrefs.contains(PrefUtils.PREF_ANALYTICS))
    }

    private fun failingTokenStore(): WordPressTokenStore {
        val failingPrefs = failingCommitPrefs()
        return WordPressTokenStore(failingPrefs, failingPrefs)
    }

    private fun failingCommitPrefs(): SharedPreferences {
        val mockPrefs = mock(SharedPreferences::class.java)
        val mockEditor = mock(SharedPreferences.Editor::class.java)
        `when`(mockPrefs.edit()).thenReturn(mockEditor)
        `when`(mockEditor.remove(any())).thenReturn(mockEditor)
        `when`(mockEditor.putBoolean(any(), any())).thenReturn(mockEditor)
        `when`(mockEditor.commit()).thenReturn(false)
        return mockPrefs
    }

    private class TestBackupAgent(context: Context) : SimplenoteBackupAgent() {
        init {
            attachBaseContext(context)
        }
    }

    private companion object {
        const val TAG = "SimplenoteBackupAgent"
    }
}
