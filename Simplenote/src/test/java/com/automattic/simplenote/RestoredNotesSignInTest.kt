package com.automattic.simplenote

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.authentication.NewCredentialsActivity
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotAccountRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.google.android.material.textfield.TextInputLayout
import com.simperium.Simperium
import com.simperium.android.AndroidClient
import com.simperium.android.AsyncAuthClient.USER_ACCESS_TOKEN_PREFERENCE
import com.simperium.android.AsyncAuthClient.USER_EMAIL_PREFERENCE
import com.simperium.client.AuthProvider
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.reset
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import org.wordpress.passcodelock.PasscodePreferenceStore

/**
 * A restore signs out while a note hasn't synced. The first open keeps it for the account it belongs to. Real buckets,
 * database, backup agent and note list; only the server is a fake.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class RestoredNotesSignInTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = FakeSimperiumServer()
    private val apps = mutableListOf<SyncedApp>()
    private val screens = mutableListOf<ActivityController<*>>()
    private var authUtils: MockedStatic<AuthUtils>? = null
    private val signedOutUser = mock<User> { on { status } doReturn User.Status.NOT_AUTHORIZED }
    private val simperium = mock<Simperium> {
        on { user } doReturn signedOutUser
        on { needsAuthorization() } doReturn true
    }

    @Before
    fun setUp() {
        ScreenshotDataOverrides.simperium = simperium
        ScreenshotAccountRepository.preparedSignIns.clear()
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, true)
        }
    }

    @After
    fun tearDown() {
        screens.asReversed().forEach { runCatching { it.pause().stop().destroy() } }
        authUtils?.close()
        apps.forEach { it.kill() }
        server.stop()
        reset(signedOutUser, simperium)
        ScreenshotDataOverrides.simperium = null
        PasscodePreferenceStore.resetPendingCleanupForTesting()
    }

    @Test
    fun theFirstOpenKeepsARestoredNoteAndTheSameAccountGetsItSynced() {
        writeUnsyncedNote()
        // As typed at an earlier sign-in.
        AndroidClient.sharedPreferences(context).edit { putString(USER_EMAIL_PREFERENCE, " Owner@Example.com") }
        restoreSignedOut()
        val restored = newApp().apply { start() }

        val list = openNoteList(restored)

        assertEquals(NOT_SYNCED, restored.noteText())
        assertEquals(View.INVISIBLE, list.findViewById<View>(R.id.drawer_layout).visibility)
        assertEquals(
            SimplenoteAuthenticationActivity::class.java.name,
            shadowOf(list).nextStartedActivity.component?.className,
        )

        restored.logIn(OWNER)
        restored.assertSyncedWith(OWNER)

        assertEquals(NOT_SYNCED, server.textOnServer(OWNER))
        assertFalse(RestoredNotes.isKept(context))
    }

    // A change that got no answer before the backup is sent again every five seconds, also with nobody signed in.
    @Test
    fun nothingOfTheNoteIsSentBeforeAnyoneSignsIn() {
        writeSentButUnanswered()
        restoreSignedOut()
        server.requests.clear()
        val restored = newApp().apply { start() }

        RobolectricTestSync.awaitQuiet()
        // Sends what waits now, instead of sleeping past the five seconds.
        val waiting = restored.buckets.keys.flatMap { restored.sentChanges(it).values }
        assertTrue("No change waits to be sent again", waiting.isNotEmpty())
        waiting.forEach { it.timer.run() }
        RobolectricTestSync.awaitQuiet()
        server.await {}
        val beforeSignIn = server.requests.filter { NOTE in it }
        restored.logIn(OWNER)
        restored.assertSyncedWith(OWNER)

        assertEquals(emptyList<String>(), beforeSignIn)
        assertEquals(NOT_SYNCED, server.textOnServer(OWNER))
    }

    @Test
    fun anotherAccountStartsWithoutTheNoteAndNothingOfItIsSent() {
        writeUnsyncedNote()
        restoreSignedOut()
        val restored = newApp().apply { start() }
        openNoteList(restored)
        giveOtherAccountANote()
        server.requests.clear()

        restored.logIn(OTHER)
        restored.assertSyncedWith(OTHER)

        assertNull(restored.noteText())
        assertNull(server.textOnServer(OTHER))
        assertEquals(emptyList<String>(), server.requests.filter { "\"$NOTE\"" in it })
        assertFalse(RestoredNotes.isKept(context))
    }

    @Test
    fun withoutAKnownEmailAnyAccountStartsWithoutTheNote() {
        writeUnsyncedNote()
        AndroidClient.sharedPreferences(context).edit { remove(USER_EMAIL_PREFERENCE) }
        restoreSignedOut()
        val restored = newApp().apply { start() }
        openNoteList(restored)
        assertEquals(NOT_SYNCED, restored.noteText())
        giveOtherAccountANote()

        restored.logIn(OWNER)

        assertNull(restored.noteText())
    }

    @Test
    fun aLogoutForgetsWhoseTheNoteWas() {
        writeUnsyncedNote()
        restoreSignedOut()
        val restored = newApp()

        restored.logOut()

        assertNull(restored.noteText())
        assertFalse(RestoredNotes.isKept(context))
    }

    @Test
    fun aPasswordSignInChecksTheAccountBeforeItStoresTheToken() {
        RestoredNotes.keep(context, OWNER)
        val preparedWhenSaved = mutableListOf<List<String?>>()
        val provider = mock<AuthProvider> {
            on { saveUser(any()) } doAnswer {
                preparedWhenSaved.add(ScreenshotAccountRepository.preparedSignIns.toList())
                Unit
            }
        }

        completePasswordSignIn(OTHER, PASSWORD, provider)

        assertEquals(listOf(listOf<String?>(OTHER)), preparedWhenSaved)
        assertFalse(RestoredNotes.isKept(context))
    }

    // The password was right and has to be changed, so there is no sign-in. An empty token would count as one that the
    // server rejected, which leads to a logout.
    @Test
    fun aPasswordThatHasToBeChangedLeavesTheNoteWaiting() {
        RestoredNotes.keep(context, OWNER)
        val user = user(OWNER, "short")

        completePasswordSignIn(OWNER, "short", mock(), user)

        verify(user).accessToken = null
        assertTrue(RestoredNotes.isKept(context))
        assertEquals(emptyList<String?>(), ScreenshotAccountRepository.preparedSignIns)
    }

    @Test
    fun aRefusedPasswordSignInStoresNoToken() {
        val provider = mock<AuthProvider>()
        ScreenshotAccountRepository.canSignIn = false
        try {
            completePasswordSignIn(OTHER, PASSWORD, provider)

            verify(provider, never()).saveUser(any())
            assertEquals(
                context.getString(R.string.magic_link_general_error),
                ShadowDialog.getLatestDialog().findViewById<TextView>(android.R.id.message).text.toString()
            )
            assertFalse(screens.last().get().isFinishing)
        } finally {
            ScreenshotAccountRepository.canSignIn = true
        }
    }

    private fun completePasswordSignIn(
        email: String,
        password: String,
        provider: AuthProvider,
        user: User = user(email, password),
    ) {
        val intent = Intent(context, NewCredentialsActivity::class.java).putExtra("EXTRA_IS_LOGIN", true)
        val screen = Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).setup()
        screens += screen
        screen.get().findViewById<TextInputLayout>(R.id.input_password)
            .editText!!.setText(password)
        ReflectionHelpers.callInstanceMethod<Unit>(
            screen.get(),
            "handleResponseSuccess",
            ReflectionHelpers.ClassParameter.from(User::class.java, user),
            ReflectionHelpers.ClassParameter.from(String::class.java, "user-id"),
            ReflectionHelpers.ClassParameter.from(String::class.java, "token"),
            ReflectionHelpers.ClassParameter.from(AuthProvider::class.java, provider),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun user(address: String, secret: String) = mock<User> {
        on { email } doReturn address
        on { password } doReturn secret
    }

    private fun newApp() = SyncedApp(context, server).also { apps += it }

    /**
     * The owner's phone, with a note in every bucket that the server never got. With nothing in the account,
     * assertSyncedWith returns before the download ends.
     */
    private fun writeUnsyncedNote() {
        val phone = SyncedApp(context, server)
        phone.logIn(OWNER)
        phone.assertSyncedWith(OWNER)
        phone.awaitChangeThreads()
        phone.disconnect()
        phone.write(NOTE, NOT_SYNCED)
        phone.kill()
    }

    private fun writeSentButUnanswered() {
        val phone = SyncedApp(context, server)
        phone.logIn(OWNER)
        phone.assertSyncedWith(OWNER)
        phone.awaitChangeThreads()
        server.holdsChanges = true
        phone.write(NOTE, NOT_SYNCED)
        phone.waitUntil("sent") { phone.buckets.keys.all { phone.storedChanges(it).first.isNotEmpty() } }
        phone.kill()
        server.holdsChanges = false
    }

    /** What the backup agent does when a restore ends on a phone with a passcode. */
    private fun restoreSignedOut() {
        assertTrue(PasscodePreferenceStore.from(context).setPasswordHmac("encoded-passcode"))
        // What the restore puts there from the backup.
        val email = AndroidClient.sharedPreferences(context).getString(USER_EMAIL_PREFERENCE, null)
        context.getSharedPreferences("backup_login", 0).edit(commit = true) { putString(USER_EMAIL_PREFERENCE, email) }
        object : SimplenoteBackupAgent() {
            init {
                attachBaseContext(context)
            }
        }.onRestoreFinished()
        assertNull(AndroidClient.sharedPreferences(context).getString(USER_ACCESS_TOKEN_PREFERENCE, null))
    }

    // As the app does after the restore, with a logout that empties [app]'s buckets.
    private fun openNoteList(app: SyncedApp): NotesActivity {
        authUtils = mockStatic(AuthUtils::class.java).apply {
            `when`<kotlinx.coroutines.Job> { AuthUtils.logOut(any(), any()) }.thenAnswer { invocation ->
                app.logOut()
                invocation.getArgument<Runnable>(1).run()
                kotlinx.coroutines.Job().apply { complete() }
            }
        }
        val list = Robolectric.buildActivity(NotesActivity::class.java).setup()
        screens += list
        shadowOf(Looper.getMainLooper()).idle()
        return list.get()
    }

    private fun giveOtherAccountANote() = server.await {
        apps.last().buckets.keys.forEach {
            server.change(server.account(OTHER), it, "theirs", JSONObject().put("content", "theirs"))
        }
    }

    private fun SyncedApp.noteText() = content(buckets.getValue("note"), NOTE)

    private fun FakeSimperiumServer.textOnServer(account: String): String? = await {
        account(account).entitiesOf("note")[NOTE]?.data?.getString("content")
    }

    companion object {
        private const val OWNER = "owner@example.com"
        private const val OTHER = "other@example.com"
        private const val PASSWORD = "correct-horse-battery"
        private const val NOTE = "own"
        private const val NOT_SYNCED = "not synced"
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
