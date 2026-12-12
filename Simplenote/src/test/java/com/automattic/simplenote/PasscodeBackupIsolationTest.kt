package com.automattic.simplenote

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.wordpress.passcodelock.PasscodePreferenceStore
import java.io.File
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PasscodeBackupIsolationTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var dedicatedPrefs: SharedPreferences
    private lateinit var defaultPrefs: SharedPreferences

    @Before
    fun setUp() {
        defaultPrefs = PreferenceManager.getDefaultSharedPreferences(application)
        dedicatedPrefs = application.getSharedPreferences(
            PasscodePreferenceStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        defaultPrefs.edit().clear().commit()
        dedicatedPrefs.edit().clear().commit()
        application.getSharedPreferences("wordpress_auth", Context.MODE_PRIVATE).edit().clear().commit()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
    }

    @After
    fun tearDown() {
        PasscodePreferenceStore.resetPendingCleanupForTesting()
    }

    @Test
    fun backupRulesExcludePasscodePrefsAndBackupCopy() {
        val legacyRules = parse("src/main/res/xml/backup_rules.xml")
        for (path in PASSCODE_PREF_PATHS) {
            assertTrue(path, hasExclusion(legacyRules.documentElement, "sharedpref", path))
        }

        val modernRules = parse("src/main/res/xml/data_extraction_rules.xml")
        for (transport in listOf("cloud-backup", "device-transfer")) {
            val section = modernRules.getElementsByTagName(transport).item(0) as Element
            for (path in PASSCODE_PREF_PATHS) {
                assertTrue("$transport/$path", hasExclusion(section, "sharedpref", path))
            }
        }
    }

    @Test
    fun prepareForBackupMovesLegacyPasscodeToDedicatedStoreAndScrubsDefaultPrefs() {
        defaultPrefs.edit()
            .putInt(PasscodePreferenceStore.PASSWORD_KEY, "1234".hashCode())
            .putBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, false)
            .commit()

        val store = PasscodePreferenceStore.from(application)
        assertTrue(store.prepareForBackup())

        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))
        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.FINGERPRINT_KEY))
        assertEquals("1234".hashCode(), dedicatedPrefs.getInt(PasscodePreferenceStore.PASSWORD_KEY, -1))
        assertFalse(dedicatedPrefs.getBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, true))
    }

    @Test
    fun prepareForBackupFailsClosedWhenDedicatedCommitFailsWithoutDeletingLegacy() {
        defaultPrefs.edit()
            .putInt(PasscodePreferenceStore.PASSWORD_KEY, "1234".hashCode())
            .commit()

        val failingDedicated = failingCommitPrefs(dedicatedPrefs)
        val store = PasscodePreferenceStore(failingDedicated, defaultPrefs) {}

        assertFalse(store.prepareForBackup())
        assertTrue(defaultPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))
    }

    @Test
    fun clearPasscodeWithRetryRetriesOnceAndInvokesKeystoreClear() {
        dedicatedPrefs.edit()
            .putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "v1:salt:mac")
            .commit()
        defaultPrefs.edit()
            .putInt(PasscodePreferenceStore.PASSWORD_KEY, "1234".hashCode())
            .commit()

        var keystoreCleared = false
        val flakyDedicated = failOnceCommitPrefs(dedicatedPrefs)
        val store = PasscodePreferenceStore(flakyDedicated, defaultPrefs) { keystoreCleared = true }

        assertTrue(store.clearPasscodeWithRetry())
        assertTrue(keystoreCleared)
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.PASSWORD_KEY))
    }

    @Test
    fun backupAgentRestoreClearsTokenAndDevicePasscodeWhenBackupHasNoPin() {
        defaultPrefs.edit()
            .putString(com.automattic.simplenote.utils.PrefUtils.PREF_WP_TOKEN, "wp-token")
            .commit()
        dedicatedPrefs.edit()
            .putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "v1:salt:mac")
            .commit()

        TestBackupAgent(application).onRestoreFinished()

        assertTrue(WordPressTokenStore.from(application).getToken().isEmpty())
        assertFalse(defaultPrefs.contains(com.automattic.simplenote.utils.PrefUtils.PREF_WP_TOKEN))
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
    }

    @Test
    fun backupAgentRestoreMovesUpstreamPinIntoDedicatedStoreInsteadOfDeletingIt() {
        // A backup made by upstream Simplenote carries its PIN in the default prefs.
        defaultPrefs.edit()
            .putString(PasscodePreferenceStore.OLD_PASSWORD_KEY, "legacy-md5")
            .putBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, false)
            .commit()
        dedicatedPrefs.edit()
            .putString(PasscodePreferenceStore.HMAC_PASSWORD_KEY, "v1:salt:mac")
            .commit()

        TestBackupAgent(application).onRestoreFinished()

        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.OLD_PASSWORD_KEY))
        assertFalse(defaultPrefs.contains(PasscodePreferenceStore.FINGERPRINT_KEY))
        assertFalse(dedicatedPrefs.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
        assertEquals("legacy-md5", dedicatedPrefs.getString(PasscodePreferenceStore.OLD_PASSWORD_KEY, null))
        assertFalse(dedicatedPrefs.getBoolean(PasscodePreferenceStore.FINGERPRINT_KEY, true))
    }

    @Test
    fun forkPinIsNeverInTheDefaultPrefsThatGetBackedUp() {
        val appLock = SimplenoteAppLock(application)
        assertTrue(appLock.setPassword("1234"))

        assertTrue(PasscodePreferenceStore.from(application).prepareForBackup())

        for (key in PASSCODE_KEYS) {
            assertFalse(key, defaultPrefs.contains(key))
        }
        assertTrue(dedicatedPrefs.contains(PasscodePreferenceStore.HMAC_PASSWORD_KEY))
    }

    @Test
    fun backupAgentOnFullBackupFailsClosedOnMalformedPasscode() {
        // Pre-migration malformed legacy passcode type causes onFullBackup to throw IOException.
        defaultPrefs.edit()
            .putLong(PasscodePreferenceStore.OLD_PASSWORD_KEY, 42L)
            .commit()
        try {
            TestBackupAgent(application).onFullBackup(null)
            fail("Expected IOException when passcode preferences cannot be scrubbed cleanly")
        } catch (expected: IOException) {
            assertTrue(expected.message!!.contains("scrub"))
        }
    }

    private class TestBackupAgent(context: Context) : SimplenoteBackupAgent() {
        init {
            attachBaseContext(context)
        }
    }

    private fun failingCommitPrefs(delegate: SharedPreferences): SharedPreferences {
        val mockPrefs = mock(SharedPreferences::class.java)
        val mockEditor = mock(SharedPreferences.Editor::class.java)
        `when`(mockPrefs.all).thenAnswer { delegate.all }
        `when`(mockPrefs.edit()).thenReturn(mockEditor)
        `when`(mockEditor.remove(org.mockito.kotlin.any())).thenReturn(mockEditor)
        `when`(mockEditor.putString(org.mockito.kotlin.any(), org.mockito.kotlin.any())).thenReturn(mockEditor)
        `when`(mockEditor.putInt(org.mockito.kotlin.any(), org.mockito.kotlin.any())).thenReturn(mockEditor)
        `when`(mockEditor.putBoolean(org.mockito.kotlin.any(), org.mockito.kotlin.any())).thenReturn(mockEditor)
        `when`(mockEditor.commit()).thenReturn(false)
        return mockPrefs
    }

    private fun failOnceCommitPrefs(delegate: SharedPreferences): SharedPreferences {
        var remainingFailures = 1
        return object : SharedPreferences by delegate {
            override fun edit(): SharedPreferences.Editor {
                val realEditor = delegate.edit()
                return object : SharedPreferences.Editor by realEditor {
                    override fun commit(): Boolean {
                        if (remainingFailures > 0) {
                            remainingFailures--
                            return false
                        }
                        return realEditor.commit()
                    }
                }
            }
        }
    }

    private fun parse(modulePath: String): Document {
        var file = File(modulePath)
        if (!file.exists()) {
            file = File("Simplenote", modulePath)
        }
        assertTrue("missing $modulePath", file.exists())
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
    }

    private fun hasExclusion(section: Element, domain: String, path: String): Boolean {
        val excludes = section.getElementsByTagName("exclude")
        for (index in 0 until excludes.length) {
            val exclude = excludes.item(index)
            if (exclude.parentNode !== section) continue
            val element = exclude as Element
            if (domain == element.getAttribute("domain") && path == element.getAttribute("path")) {
                return true
            }
        }
        return false
    }

    private companion object {
        val PASSCODE_PREF_PATHS = listOf("passcode_lock.xml", "passcode_lock.xml.bak")
        val PASSCODE_KEYS = listOf(
            PasscodePreferenceStore.HMAC_PASSWORD_KEY,
            PasscodePreferenceStore.PASSWORD_KEY,
            PasscodePreferenceStore.OLD_PASSWORD_KEY,
            PasscodePreferenceStore.FINGERPRINT_KEY,
        )
    }
}
