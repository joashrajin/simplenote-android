package com.automattic.simplenote

import android.app.Application
import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.automattic.simplenote.utils.WordPressTokenStore
import com.simperium.android.AndroidClient
import com.simperium.android.AsyncAuthClient.USER_ACCESS_TOKEN_PREFERENCE
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A logout that couldn't clear everything, over the app's own buckets and database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LogoutLeftoversTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = FakeSimperiumServer()
    private val apps = mutableListOf<SyncedApp>()

    @Before
    fun setUp() {
        requireAccount(true)
    }

    @After
    fun tearDown() = apps.forEach { it.kill() }

    @Test
    fun aRetryClearsWhatTheLogoutCouldNot() {
        val app = logOutWithStuckNotes()
        app.execSql("DROP TRIGGER stuck_notes")

        val next = restart(app)
        next.finishLogout()

        assertNull(next.content(OLD_NOTE))
    }

    @Test
    fun noSignInOnTopOfNotesThatCannotBeCleared() {
        val app = logOutWithStuckNotes()

        val next = restart(app)

        assertFalse(next.signIn(OTHER))
        assertNull(token())
        next.execSql("DROP TRIGGER stuck_notes")
        assertTrue(next.signIn(OTHER))
        assertNull(next.content(OLD_NOTE))
    }

    @Test
    fun withoutARequiredAccountALogoutIsNeitherRepeatedNorInTheWayOfASignIn() {
        requireAccount(false)
        val app = logOutWithStuckNotes()
        app.create(NEW_NOTE)
        app.execSql("DROP TRIGGER stuck_notes")

        val next = restart(app)
        next.finishLogout()

        assertEquals(TEXT, next.content(OLD_NOTE))
        assertTrue(next.signIn(OTHER))
        assertEquals(TEXT, next.content(NEW_NOTE))
    }

    @Test
    fun aLogoutCutShortAfterTheLoginIsGoneIsFinished() {
        val app = newApp(context)
        app.logIn(OWNER)
        writeWhileConnected(app, OLD_NOTE, TEXT)
        app.disconnect()

        // The process dies between the removal of the login and the first reset.
        app.rememberLogout()
        AndroidClient.sharedPreferences(context).edit().remove(USER_ACCESS_TOKEN_PREFERENCE).commit()
        val next = restart(app)
        next.finishLogout()

        assertNull(next.content(OLD_NOTE))
    }

    @Test
    fun theWordPressTokenIsClearedByTheRepeat() {
        val tokens = WordPressTokenStore.from(context)
        val app = logOutWithStuckNotes()
        app.execSql("DROP TRIGGER stuck_notes")
        // As if the process had died before the logout reached it.
        tokens.setToken("old account's")

        restart(app).finishLogout()

        assertEquals("", tokens.getToken())
    }

    @Test
    fun theOwnerOfRestoredNotesDownloadsThemAgainAfterACutShortRemoval() {
        val app = newApp(context)
        app.logIn(OWNER)
        writeWhileConnected(app, OLD_NOTE, TEXT)
        app.disconnect()
        app.execSql("CREATE TRIGGER stuck_ghosts BEFORE DELETE ON changeVersions BEGIN SELECT RAISE(ABORT, 'full'); END")
        AndroidClient.sharedPreferences(context).edit().remove(USER_ACCESS_TOKEN_PREFERENCE).commit()
        assertTrue(RestoredNotes.keep(context, OWNER))

        // Somebody else signs in, and the removal stops after the notes' rows.
        assertFalse(app.signIn(OTHER))
        assertNull(app.content(OLD_NOTE))
        app.execSql("DROP TRIGGER stuck_ghosts")
        assertTrue(app.changeVersions() > 0)

        assertTrue(app.signIn(OWNER))

        assertEquals(0, app.changeVersions())
    }

    private fun logOutWithStuckNotes(): SyncedApp {
        val app = newApp(context)
        app.logIn(OWNER)
        writeWhileConnected(app, OLD_NOTE, TEXT)
        app.disconnect()
        app.execSql(
            "CREATE TRIGGER stuck_notes BEFORE DELETE ON objects WHEN OLD.bucket = 'note' " +
                "BEGIN SELECT RAISE(ABORT, 'full'); END"
        )
        app.logOut()
        assertEquals(TEXT, app.content(OLD_NOTE))
        return app
    }

    /** The server answers only once Simperium has the change, which [SyncedApp.write] has to see. */
    private fun writeWhileConnected(app: SyncedApp, key: String, text: String) {
        server.holdsAnswers = true
        try {
            app.write(key, text)
        } finally {
            server.holdsAnswers = false
            server.await { server.sendHeldAnswers() }
        }
    }

    private fun requireAccount(isRequired: Boolean) = PreferenceManager.getDefaultSharedPreferences(context)
        .edit()
        .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, isRequired)
        .commit()

    private fun newApp(context: Context) = SyncedApp(context, server).also { apps += it }

    private fun restart(app: SyncedApp): SyncedApp {
        app.kill()
        apps -= app
        return newApp(context)
    }

    private fun token() = AndroidClient.sharedPreferences(context).getString(USER_ACCESS_TOKEN_PREFERENCE, null)

    private companion object {
        const val OWNER = "owner@example.com"
        const val OTHER = "other@example.com"
        const val OLD_NOTE = "old"
        const val NEW_NOTE = "new"
        const val TEXT = "text"

        // Simperium's client loads a key store of a version that Robolectric's Bouncy Castle refuses by default.
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
