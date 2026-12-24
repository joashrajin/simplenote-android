package com.automattic.simplenote

import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.screenshottest.ScreenshotAccountRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.reset
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/**
 * A rejected login keeps the old account's token and notes until the note list logs out, while the account counts as
 * logged out. A login link for another account must not log in on top of those notes: it opens the note list, whose
 * warning and logout come first. A link for the same account still logs in, and the notes stay to sync.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class DeepLinkActivityRejectedLoginTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private var storedStatus = User.Status.NOT_AUTHORIZED
    private var storedEmail: String? = STORED_EMAIL
    private var storedToken = "stored token"
    private val user = mock<User> {
        on { status } doAnswer { storedStatus }
        on { hasAccessToken() } doReturn true
        on { accessToken } doAnswer { storedToken }
        on { email } doAnswer { storedEmail }
    }
    private val simperium = mock<Simperium> { on { user } doReturn user }

    @Before
    fun setUp() {
        ScreenshotDataOverrides.simperium = simperium
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        ScreenshotDataOverrides.simperium = null
        ScreenshotAccountRepository.loggedIn = false
        ScreenshotAccountRepository.tokenLogins.clear()
        reset(user, simperium)
    }

    @Test
    fun aTokenLinkForAnotherAccountOpensTheNoteListWithoutLoggingIn() {
        val activity = launch(tokenLink(OTHER_EMAIL_BASE64))

        assertOpenedTheNoteListWithoutLoggingIn(activity)
    }

    @Test
    fun anAuthCodeLinkForAnotherAccountOpensTheNoteListWithoutTheCodeLogin() {
        val activity = launch(authCodeLink(OTHER_EMAIL_BASE64))

        assertOpenedTheNoteListWithoutLoggingIn(activity)
    }

    @Test
    fun aTokenLinkWithNoStoredEmailOpensTheNoteListWithoutLoggingIn() {
        storedEmail = null

        val activity = launch(tokenLink(OTHER_EMAIL_BASE64))

        assertOpenedTheNoteListWithoutLoggingIn(activity)
    }

    @Test
    fun anAuthCodeLinkWithNoStoredEmailOpensTheNoteListWithoutTheCodeLogin() {
        storedEmail = null

        val activity = launch(authCodeLink(OTHER_EMAIL_BASE64))

        assertOpenedTheNoteListWithoutLoggingIn(activity)
    }

    // After a cold start the stored login counts as logged out until the server accepts it, though it isn't rejected.
    // A link for another account then says that an account is already logged in, as it does once the login is accepted.
    @Test
    fun aTokenLinkForAnotherAccountWhileTheStoredLoginIsUncheckedSaysAnAccountIsLoggedIn() {
        storedStatus = User.Status.UNKNOWN

        val activity = launch(tokenLink(OTHER_EMAIL_BASE64))

        assertOpenedTheNoteListWithoutLoggingIn(activity, isAlreadyLoggedInShown = true)
    }

    @Test
    fun anAuthCodeLinkForAnotherAccountWhileTheStoredLoginIsUncheckedSaysAnAccountIsLoggedIn() {
        storedStatus = User.Status.UNKNOWN

        val activity = launch(authCodeLink(OTHER_EMAIL_BASE64))

        assertOpenedTheNoteListWithoutLoggingIn(activity, isAlreadyLoggedInShown = true)
    }

    // After a cold start the stored login counts as logged out until the server accepts it.
    @Test
    fun aTokenLinkForTheSameAccountKeepsAStoredLoginTheServerThenAccepts() {
        storedStatus = User.Status.UNKNOWN
        val activity = launch(tokenLink(STORED_EMAIL_UPPER_CASE_BASE64))
        assertFalse(activity.isFinishing)

        serverAnswers(User.Status.AUTHORIZED)

        assertOpenedTheNoteListWithoutLoggingIn(activity)
    }

    @Test
    fun aTokenLinkForTheSameAccountLogsInWhenTheServerThenRefusesTheStoredLogin() {
        storedStatus = User.Status.UNKNOWN
        val activity = launch(tokenLink(STORED_EMAIL_UPPER_CASE_BASE64))

        serverAnswers(User.Status.NOT_AUTHORIZED)
        confirm()

        assertEquals(
            listOf<Pair<String?, String?>>(STORED_EMAIL_UPPER_CASE to TOKEN),
            ScreenshotAccountRepository.tokenLogins
        )
        assertTrue(activity.isFinishing)
    }

    @Test
    fun aTokenLinkForTheSameAccountKeepsAStoredLoginTheServerCannotCheck() {
        storedStatus = User.Status.UNKNOWN
        val activity = launch(tokenLink(STORED_EMAIL_UPPER_CASE_BASE64))

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))

        assertOpenedTheNoteListWithoutLoggingIn(activity)
    }

    @Test
    fun aTokenLinkForAnotherAccountLogsInWhenTheStoredTokenIsEmpty() {
        storedStatus = User.Status.UNKNOWN
        storedToken = ""
        val activity = launch(tokenLink(OTHER_EMAIL_BASE64))

        confirm()

        assertEquals(
            listOf<Pair<String?, String?>>("other@example.com" to TOKEN),
            ScreenshotAccountRepository.tokenLogins
        )
        assertTrue(activity.isFinishing)
    }

    @Test
    fun aTokenLinkForTheSameAccountInAnotherCaseStillLogsIn() {
        val activity = launch(tokenLink(STORED_EMAIL_UPPER_CASE_BASE64))

        confirm()

        assertEquals(
            listOf<Pair<String?, String?>>(STORED_EMAIL_UPPER_CASE to TOKEN),
            ScreenshotAccountRepository.tokenLogins
        )
        assertTrue(activity.isFinishing)
    }

    @Test
    fun anAuthCodeLinkForTheSameAccountStillStartsTheCodeLogin() {
        val activity = launch(authCodeLink(STORED_EMAIL_UPPER_CASE_BASE64))

        confirm()

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(SimplenoteAuthenticationActivity::class.java.name, started.component?.className)
        assertEquals(
            STORED_EMAIL_UPPER_CASE,
            started.getStringExtra(SimplenoteAuthenticationActivity.KEY_MAGIC_LINK_AUTH_KEY)
        )
    }

    private fun serverAnswers(status: User.Status) {
        storedStatus = status
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    }

    private fun confirm() {
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertOpenedTheNoteListWithoutLoggingIn(
        activity: DeepLinkActivity,
        isAlreadyLoggedInShown: Boolean = false
    ) {
        assertNull(ShadowDialog.getLatestDialog()?.takeIf { it.isShowing })
        assertTrue(ScreenshotAccountRepository.tokenLogins.isEmpty())
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertNotEquals(SimplenoteAuthenticationActivity::class.java.name, started.component?.className)
        assertEquals(isAlreadyLoggedInShown, started.getBooleanExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, false))
        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)
    }

    private fun launch(link: String): DeepLinkActivity = Robolectric
        .buildActivity(DeepLinkActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.parse(link)))
        .setup()
        .get()

    private fun tokenLink(encodedEmail: String) = "simplenote://login?email=$encodedEmail&token=$TOKEN"

    private fun authCodeLink(encodedEmail: String) =
        "https://app.simplenote.com/login?email=$encodedEmail&auth_code=$AUTH_CODE"

    private companion object {
        const val STORED_EMAIL = "test@example.com"
        const val STORED_EMAIL_UPPER_CASE = "Test@Example.com"

        // "Test@Example.com" and "other@example.com"
        const val STORED_EMAIL_UPPER_CASE_BASE64 = "VGVzdEBFeGFtcGxlLmNvbQ=="
        const val OTHER_EMAIL_BASE64 = "b3RoZXJAZXhhbXBsZS5jb20="
        const val TOKEN = "token123"
        const val AUTH_CODE = "123456"
    }
}
