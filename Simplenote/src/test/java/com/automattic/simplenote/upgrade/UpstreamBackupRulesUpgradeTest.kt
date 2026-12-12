package com.automattic.simplenote.upgrade

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.SimplenoteAppLock
import com.automattic.simplenote.SimplenoteBackupAgent
import com.automattic.simplenote.utils.WordPressTokenStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.wordpress.passcodelock.AndroidKeyStorePasscodeKeyProvider
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.PasscodePreferenceStore
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Upstream 2.40 used Auto Backup with no rules, so only the platform's own exclusions applied.
 * The fork may exclude its secrets, but must not stop backing up the user's notes and settings,
 * and must keep excluding everything upstream excluded (nothing beyond the platform defaults,
 * which only apply while the rules stay exclude-only).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UpstreamBackupRulesUpgradeTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        clearAll()
    }

    @After
    fun tearDown() {
        clearAll()
    }

    @Test
    fun manifestKeepsAutoBackupOn() {
        val app = parse("src/main/AndroidManifest.xml").getElementsByTagName("application").item(0) as Element

        assertEquals("true", app.getAttribute("android:allowBackup"))
        // With a backup agent, only fullBackupOnly keeps Auto Backup (and its rules) in charge.
        assertTrue(app.getAttribute("android:backupAgent").isNotEmpty())
        assertEquals("true", app.getAttribute("android:fullBackupOnly"))
        assertEquals("@xml/backup_rules", app.getAttribute("android:fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", app.getAttribute("android:dataExtractionRules"))
    }

    @Test
    fun rulesOnlyExcludeTheForksSecretsInEveryTransport() {
        val legacy = parse("src/main/res/xml/backup_rules.xml").documentElement
        val modern = parse("src/main/res/xml/data_extraction_rules.xml").documentElement
        val sections = listOf(legacy) + listOf("cloud-backup", "device-transfer").map {
            val nodes = modern.getElementsByTagName(it)
            assertEquals(it, 1, nodes.length)
            nodes.item(0) as Element
        }

        for (section in sections) {
            // An <include> would switch off every platform default exclusion.
            assertEquals(section.tagName, 0, section.getElementsByTagName("include").length)
            assertEquals(section.tagName, ALLOWED_EXCLUSIONS, exclusions(section))
        }
    }

    @Test
    fun scrubbingBeforeBackupKeepsUpstreamSettingsPinAndToken() {
        Upstream240.seedSettings(application)
        Upstream240.defaultPrefs(application).edit()
            .putInt(Upstream240.PASSWORD_KEY, Upstream240.hashCodeVerifier(PIN))
            .putBoolean(Upstream240.FINGERPRINT_KEY, false)
            .putString(Upstream240.WP_TOKEN, TOKEN)
            .commit()
        val settings = settingsSnapshot()

        // What SimplenoteBackupAgent.onFullBackup does before the platform copies the files.
        assertTrue(WordPressTokenStore.from(application).prepareForBackup())
        assertTrue(PasscodePreferenceStore.from(application).prepareForBackup())

        assertEquals(settings, settingsSnapshot())
        val appLock = SimplenoteAppLock(application)
        assertTrue(appLock.isPasswordLocked())
        assertFalse(appLock.isFingerprintEnabled())
        assertTrue(appLock.verifyPassword(PIN))
        assertEquals(TOKEN, WordPressTokenStore.from(application).getToken())
    }

    @Test
    fun restoringAnUpstreamBackupKeepsTheSettings() {
        Upstream240.seedSettings(application)
        val settings = settingsSnapshot()

        TestBackupAgent(application).onRestoreFinished()

        assertEquals(settings, settingsSnapshot())
    }

    @Test
    fun restoringAnUpstreamBackupWithAPinKeepsTheAppLocked() {
        Upstream240.seedSettings(application)
        Upstream240.defaultPrefs(application).edit()
            .putInt(Upstream240.PASSWORD_KEY, Upstream240.hashCodeVerifier(PIN))
            .putBoolean(Upstream240.FINGERPRINT_KEY, false)
            .commit()

        TestBackupAgent(application).onRestoreFinished()

        val appLock = SimplenoteAppLock(application)
        assertTrue(appLock.isPasswordLocked())
        assertFalse(appLock.isFingerprintEnabled())
        assertFalse(appLock.verifyPassword(WRONG_PIN))
        assertTrue(appLock.verifyPassword(PIN))

        // The restored PIN no longer sits in the default prefs that the next backup copies.
        for (key in SECRET_KEYS) {
            assertFalse(key, Upstream240.defaultPrefs(application).contains(key))
        }
    }

    @Test
    fun restoringAnUpstreamBackupWithAnMd5PinKeepsTheAppLocked() {
        Upstream240.defaultPrefs(application).edit()
            .putString(Upstream240.OLD_MD5_PASSWORD_KEY, Upstream240.md5Verifier(PIN))
            .commit()

        TestBackupAgent(application).onRestoreFinished()

        val appLock = SimplenoteAppLock(application)
        assertTrue(appLock.isPasswordLocked())
        assertTrue(appLock.verifyPassword(PIN))
    }

    private fun settingsSnapshot(): Map<String, Any?> =
        Upstream240.defaultPrefs(application).all.filterKeys { it !in SECRET_KEYS }

    private fun exclusions(section: Element): Set<Pair<String, String>> {
        val nodes = section.getElementsByTagName("exclude")
        return (0 until nodes.length)
            .map { nodes.item(it) as Element }
            .filter { it.parentNode === section }
            .map { it.getAttribute("domain") to it.getAttribute("path") }
            .toSet()
    }

    private fun parse(modulePath: String): Document {
        var file = File(modulePath)
        if (!file.exists()) {
            file = File("Simplenote", modulePath)
        }
        assertTrue("missing $modulePath", file.exists())
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
    }

    private fun clearAll() {
        Upstream240.defaultPrefs(application).edit().clear().commit()
        application.getSharedPreferences(PasscodePreferenceStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        application.getSharedPreferences("wordpress_auth", Context.MODE_PRIVATE).edit().clear().commit()
        AppLockManager.getInstance().setCurrentAppLock(null)
        PasscodePreferenceStore.resetPendingCleanupForTesting()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
    }

    private class TestBackupAgent(context: Context) : SimplenoteBackupAgent() {
        init {
            attachBaseContext(context)
        }
    }

    private companion object {
        const val PIN = "1234"
        const val WRONG_PIN = "9876"
        const val TOKEN = "upstream-wp-token"
        val SECRET_KEYS = setOf(
            Upstream240.PASSWORD_KEY,
            Upstream240.OLD_MD5_PASSWORD_KEY,
            Upstream240.FINGERPRINT_KEY,
            Upstream240.WP_TOKEN,
        )

        /** The fork's secrets. Notes, settings, scroll positions and sync times stay in the backup. */
        val ALLOWED_EXCLUSIONS = setOf(
            "sharedpref" to "passcode_lock.xml",
            "sharedpref" to "passcode_lock.xml.bak",
            "sharedpref" to "simperium.xml",
            "sharedpref" to "wordpress_auth.xml",
            "database" to "tracks.db",
            "database" to "tracks.db-journal",
            "database" to "tracks.db-wal",
            "database" to "tracks.db-shm",
        )
    }
}
