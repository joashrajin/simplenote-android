package com.automattic.simplenote

import android.app.Application
import android.app.backup.BackupAgent
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.WordPressTokenStore
import com.simperium.android.AndroidClient
import com.simperium.android.AsyncAuthClient.USER_ACCESS_TOKEN_PREFERENCE
import com.simperium.android.AsyncAuthClient.USER_EMAIL_PREFERENCE
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers
import org.wordpress.passcodelock.PasscodePreferenceStore
import java.io.File
import java.io.IOException

/**
 * Runs Android's own full backup and restore filtering against the app's rules: backup_rules.xml on SDK 29, and
 * data_extraction_rules.xml on SDK 35.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29, 35], shadows = [ShadowFullBackup::class])
class SimplenoteBackupLoginTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val sharedPrefs = File(application.applicationInfo.dataDir, "shared_prefs")
    private val agent = TestBackupAgent(application)

    @Before
    fun setUp() {
        // The framework keeps the first rules it parses for a package, with that test's data folder in them.
        ReflectionHelpers.getStaticField<MutableMap<*, *>>(
            Class.forName("android.app.backup.FullBackup"),
            "kPackageBackupSchemeMap",
        ).clear()
        // Robolectric does not read this one from the manifest.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val rules = R.xml.data_extraction_rules
            ReflectionHelpers.setField(application.applicationInfo, "dataExtractionRulesRes", rules)
        }
        newInstall()
        ShadowFullBackup.reset()
    }

    @After
    fun tearDown() {
        ShadowFullBackup.reset()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
    }

    @Test
    fun withoutAPasscodeTheLoginComesBackOnTheNewInstall() {
        signIn()
        val backup = backUp()
        newInstall()

        restore(backup)

        assertEquals(TOKEN, login().getString(USER_ACCESS_TOKEN_PREFERENCE, null))
        assertEquals(EMAIL, login().getString(USER_EMAIL_PREFERENCE, null))
        assertTrue(loginCopy().all.isEmpty())
    }

    @Test
    fun aDeviceTransferFollowsTheSameRule() {
        transferToAnotherDevice()
        signIn()
        val open = backUp()
        newInstall()
        restore(open)
        assertEquals(TOKEN, login().getString(USER_ACCESS_TOKEN_PREFERENCE, null))

        setPasscode()

        assertNothingHoldsTheToken(backUp())
    }

    @Test
    fun theNoteDatabaseAndItsQueueComeBack() {
        assertTheNoteDatabaseComesBack()
    }

    @Test
    fun theNoteDatabaseAndItsQueueComeBackAfterADeviceTransfer() {
        transferToAnotherDevice()

        assertTheNoteDatabaseComesBack()
    }

    @Test
    fun theBackupOnlyReadsTheLoginAndLeavesNoCopy() {
        signIn()
        val loginFile = File(sharedPrefs, "simperium.xml")
        val before = loginFile.readBytes()
        val during = mutableListOf<ByteArray>()
        ShadowFullBackup.onSend = { during += loginFile.readBytes() }

        backUp()

        assertTrue(during.isNotEmpty())
        during.forEach { assertArrayEquals(before, it) }
        assertArrayEquals(before, loginFile.readBytes())
        assertTrue(loginCopy().all.isEmpty())
    }

    @Test
    fun aBackupThatFailsLeavesNoCopy() {
        signIn()
        ShadowFullBackup.failOnFirstFile = true

        try {
            backUp()
            fail("Expected the backup to fail")
        } catch (expected: IOException) {
            assertTrue(loginCopy().all.isEmpty())
        }
    }

    @Test
    fun withAPasscodeNothingSentHoldsTheToken() {
        signIn()
        setPasscode()

        val backup = backUp()

        assertNothingHoldsTheToken(backup)
        newInstall()
        restore(backup)
        assertNull(login().getString(USER_ACCESS_TOKEN_PREFERENCE, null))
    }

    @Test
    fun withAPasscodeTheRestoredNotesWaitForTheSameAccount() {
        signIn()
        setPasscode()
        val backup = backUp()
        newInstall()

        restore(backup)

        assertNotesWaitForTheSameAccount()
    }

    @Test
    fun aBackupMadeWhileTheNotesWaitRestoresThemStillWaiting() {
        val from240 = backupFrom240(passcode = "1234".hashCode())
        newInstall()
        restore(from240)
        val backup = backUp()
        newInstall()

        restore(backup)

        assertNotesWaitForTheSameAccount()
    }

    @Test
    fun withAPasscodeAHalfWrittenLoginFileIsNotSentEither() {
        signIn()
        setPasscode()
        File(sharedPrefs, "simperium.xml").copyTo(File(sharedPrefs, "simperium.xml.bak"))

        assertNothingHoldsTheToken(backUp())
    }

    @Test
    fun aPasscodeInTheOldFormatAlsoKeepsTheLoginOnThePhone() {
        signIn()
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putInt(PasscodePreferenceStore.PASSWORD_KEY, "1234".hashCode())
            .commit()

        assertNothingHoldsTheToken(backUp())
    }

    @Test
    fun aCopyLeftByAnEarlierBackupIsNotSentOnceAPasscodeIsSet() {
        signIn()
        loginCopy().edit().putString(USER_ACCESS_TOKEN_PREFERENCE, TOKEN).commit()
        setPasscode()

        assertNothingHoldsTheToken(backUp())
    }

    @Test
    fun theOtherSecretsStayOutOfTheBackup() {
        signIn()
        setPasscode()
        WordPressTokenStore.from(application).setToken("wordpress-token")
        PreferenceManager.getDefaultSharedPreferences(application).edit().putBoolean("sent", true).commit()
        application.getDatabasePath("tracks.db").apply { parentFile!!.mkdirs() }.writeText("events")

        val sent = backUp().keys.map { it.name }

        assertTrue(sent.toString(), "${application.packageName}_preferences.xml" in sent)
        assertFalse(sent.toString(), "wordpress_auth.xml" in sent)
        assertFalse(sent.toString(), "passcode_lock.xml" in sent)
        assertFalse(sent.toString(), "tracks.db" in sent)
        assertFalse(sent.toString(), "simperium.xml" in sent)
    }

    @Test
    fun aBackupFrom240KeepsTheLogin() {
        val backup = backupFrom240(passcode = null)
        newInstall()

        restore(backup)

        assertEquals(TOKEN, login().getString(USER_ACCESS_TOKEN_PREFERENCE, null))
        assertEquals(EMAIL, login().getString(USER_EMAIL_PREFERENCE, null))
        assertFalse(RestoredNotes.isKept(application))
        assertTrue(loginCopy().all.isEmpty())
    }

    @Test
    fun aBackupFrom240WithAPasscodeIsRestoredSignedOut() {
        val backup = backupFrom240(passcode = "1234".hashCode())
        newInstall()

        restore(backup)

        assertNull(login().getString(USER_ACCESS_TOKEN_PREFERENCE, null))
        assertNull(login().getString(USER_EMAIL_PREFERENCE, null))
        assertNull(PasscodePreferenceStore.from(application).getPassword())
        assertNotesWaitForTheSameAccount()
        assertTrue(loginCopy().all.isEmpty())
    }

    @Test
    fun aBackupFrom240WithAPasscodeRestoredOverAnOpenedInstallIsSignedOut() {
        val backup = backupFrom240(passcode = "1234".hashCode())
        newInstall()
        // The first look at the passcode, as at any launch, moves the install to the new store.
        assertNull(PasscodePreferenceStore.from(application).getPassword())
        signIn()

        restore(backup)

        assertNull(login().getString(USER_ACCESS_TOKEN_PREFERENCE, null))
    }

    @Test
    fun aLoginThatCannotBeRemovedStaysBehindThePasscode() {
        val backup = backupFrom240(passcode = "1234".hashCode())
        newInstall()
        signIn()
        agent.failLoginCommits = true

        restore(backup)

        assertNotNull(PasscodePreferenceStore.from(application).getPassword())
    }

    @Test
    fun aHalfWrittenLoginFileFrom240DoesNotGetPastThePasscode() {
        val halfWritten = File(sharedPrefs, "simperium.xml.bak")
        val backup = backupFrom240(passcode = "1234".hashCode())
        val bytes = backup.getValue(File(sharedPrefs, "simperium.xml"))
        newInstall()

        restore(backup + (halfWritten to bytes))

        assertNull(login().getString(USER_ACCESS_TOKEN_PREFERENCE, null))
    }

    @Test
    fun aBackupWithoutALoginChangesNothing() {
        val backup = backUp()
        newInstall()
        signIn()

        restore(backup)

        assertEquals(TOKEN, login().getString(USER_ACCESS_TOKEN_PREFERENCE, null))
    }

    // Installs from before 1.5.6 lack the setting that sends a signed-out user to the login screen.
    @Test
    fun aRestoreThatSignsOutAlsoAsksForTheAccount() {
        val backup = backupFrom240(passcode = "1234".hashCode(), accountRequired = false)
        newInstall()

        restore(backup)

        assertTrue(PreferenceManager.getDefaultSharedPreferences(application).getBoolean(ACCOUNT_REQUIRED, false))
    }

    @Test
    fun aBackupRestoredOverWaitingNotesNamesItsOwnAccount() {
        signIn()
        setPasscode()
        val backup = backUp()
        newInstall()
        RestoredNotes.keep(application, OTHER_EMAIL)

        restore(backup)

        assertNotesWaitForTheSameAccount()
    }

    @Test
    fun waitingNotesKeepTheirAccountOverAnInstallSignedInToAnother() {
        RestoredNotes.keep(application, EMAIL)
        val backup = backUp()
        newInstall()
        signIn(OTHER_EMAIL)
        setPasscode()

        restore(backup)

        assertNotesWaitForTheSameAccount()
    }

    // A sign-in that didn't finish leaves its email without a token.
    @Test
    fun anEmailTypedWhileTheNotesWaitDoesNotBecomeTheirAccount() {
        RestoredNotes.keep(application, EMAIL)
        login().edit().putString(USER_EMAIL_PREFERENCE, OTHER_EMAIL).commit()
        val backup = backUp()
        newInstall()

        restore(backup)

        assertNotesWaitForTheSameAccount()
    }

    @Test
    fun aBackupThatNamesNobodyDoesNotTakeTheAccountOfTheInstallItReplaces() {
        val backup = backUp()
        newInstall()
        signIn(OTHER_EMAIL)
        PreferenceManager.getDefaultSharedPreferences(application).edit().putBoolean(ACCOUNT_REQUIRED, true).commit()
        setPasscode()

        restore(backup)

        assertTrue(RestoredNotes.isForAnotherAccount(application, OTHER_EMAIL))
    }

    private fun assertNotesWaitForTheSameAccount() {
        assertNull(login().getString(USER_ACCESS_TOKEN_PREFERENCE, null))
        assertTrue(RestoredNotes.isAwaitingSignIn(application))
        assertFalse(RestoredNotes.isForAnotherAccount(application, EMAIL))
        assertTrue(RestoredNotes.isForAnotherAccount(application, OTHER_EMAIL))
    }

    private fun signIn(email: String = EMAIL) {
        login().edit()
            .putString(USER_ACCESS_TOKEN_PREFERENCE, TOKEN)
            .putString(USER_EMAIL_PREFERENCE, email)
            .commit()
    }

    private fun login() = AndroidClient.sharedPreferences(application)

    private fun loginCopy() = application.getSharedPreferences("backup_login", Context.MODE_PRIVATE)

    private fun transferToAnotherDevice() {
        // Before Android 12 both kinds of backup follow the same rules.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ReflectionHelpers.setField(BackupAgent::class.java, agent, "mBackupDestination", DEVICE_TRANSFER)
        }
    }

    private fun assertTheNoteDatabaseComesBack() {
        val database = application.getDatabasePath("simperium-store")
        database.parentFile!!.mkdirs()
        database.writeText("notes and unsent changes")
        val backup = backUp()
        newInstall()
        database.parentFile!!.mkdirs()

        restore(backup)

        assertEquals("notes and unsent changes", database.readText())
    }

    private fun setPasscode() {
        assertTrue(PasscodePreferenceStore.from(application).setPasswordHmac("encoded-passcode"))
    }

    private fun backUp(): Map<File, ByteArray> {
        ShadowFullBackup.sent.clear()
        agent.onFullBackup(mock(FullBackupDataOutput::class.java))
        return ShadowFullBackup.sent.toMap()
    }

    /** The files 2.40, which had no backup rules, would send: Simperium's own file and the default preferences. */
    private fun backupFrom240(passcode: Int?, accountRequired: Boolean = true): Map<File, ByteArray> {
        signIn()
        val defaults = PreferenceManager.getDefaultSharedPreferences(application)
        if (accountRequired) {
            defaults.edit().putBoolean(ACCOUNT_REQUIRED, true).commit()
        }
        if (passcode != null) {
            defaults.edit().putInt(PasscodePreferenceStore.PASSWORD_KEY, passcode).commit()
        }
        return sharedPrefs.listFiles()!!
            .filter { it.name == "simperium.xml" || it.name.endsWith("_preferences.xml") }
            .associateWith { it.readBytes() }
    }

    private fun restore(backup: Map<File, ByteArray>) {
        for ((file, bytes) in backup.filterKeys { !it.isDirectory }) {
            val source = File.createTempFile("restore", null, application.cacheDir).apply { writeBytes(bytes) }
            ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY).use {
                // Android hands over the canonical path, and matches the excludes against it as written.
                val destination = file.canonicalFile
                agent.onRestoreFile(it, bytes.size.toLong(), destination, BackupAgent.TYPE_FILE, OWNER_ONLY, 0L)
            }
        }
        forgetLoadedPreferences()
        agent.onRestoreFinished()
    }

    private fun newInstall() {
        sharedPrefs.deleteRecursively()
        application.getDatabasePath("simperium-store").parentFile?.deleteRecursively()
        forgetLoadedPreferences()
    }

    /** Android reloads preferences after each restored file, which calling the agent directly does not. */
    private fun forgetLoadedPreferences() {
        ReflectionHelpers.getStaticField<MutableMap<*, *>?>(
            Class.forName("android.app.ContextImpl"),
            "sSharedPrefsCache",
        )?.clear()
        PasscodePreferenceStore.resetPendingCleanupForTesting()
    }

    private fun assertNothingHoldsTheToken(backup: Map<File, ByteArray>) {
        for ((file, bytes) in backup) {
            val content = String(bytes)
            assertFalse(file.name, TOKEN in content)
        }
    }

    private class TestBackupAgent(private val context: Context) : SimplenoteBackupAgent() {
        var failLoginCommits = false

        init {
            attachBaseContext(context)
        }

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val preferences = super.getSharedPreferences(name, mode)
            return if (failLoginCommits && name == "simperium") FailingCommits(preferences) else preferences
        }

        // Overrides a hidden method. Robolectric's version points at an empty folder the app never writes to.
        @Suppress("unused")
        fun createCredentialProtectedStorageContext(): Context = context
    }

    private class FailingCommits(private val real: SharedPreferences) : SharedPreferences by real {
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by real.edit() {
            override fun commit() = false
        }
    }

    private companion object {
        const val TOKEN = "fake-simperium-token"
        const val EMAIL = "restore-test@example.com"
        const val OTHER_EMAIL = "other@example.com"
        const val ACCOUNT_REQUIRED = "pref_key_account_required"
        const val OWNER_ONLY = 384L
        const val DEVICE_TRANSFER = 1
    }
}

/** Records every file the framework is asked to put in the backup. */
@Implements(className = "android.app.backup.FullBackup")
class ShadowFullBackup {
    companion object {
        val sent = LinkedHashMap<File, ByteArray>()
        var failOnFirstFile = false
        var onSend: () -> Unit = {}

        fun reset() {
            sent.clear()
            failOnFirstFile = false
            onSend = {}
        }

        @Suppress("unused", "UNUSED_PARAMETER")
        @JvmStatic
        @Implementation
        fun backupToTar(
            packageName: String?,
            domain: String?,
            linkdomain: String?,
            rootpath: String?,
            path: String,
            output: FullBackupDataOutput?,
        ): Int {
            if (failOnFirstFile) {
                throw IOException("transport failed")
            }
            onSend()
            val file = File(path)
            if (file.isFile) {
                sent[file] = file.readBytes()
            }
            return 0
        }
    }
}
