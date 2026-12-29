package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.repositories.AccountRepository
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AuthUtilsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun extractEmailFromMagicLinkWithValidEmail() {
        // "test@example.com" base64 encoded without padding or with padding
        val uri = Uri.parse("https://simplenote.com/magic?email=dGVzdEBleGFtcGxlLmNvbQ==")
        val email = AuthUtils.extractEmailFromMagicLink(uri)
        assertEquals("test@example.com", email)
    }

    @Test
    fun extractEmailFromMagicLinkWithMissingEmailParameterReturnsNull() {
        val uri = Uri.parse("https://simplenote.com/magic")
        assertNull(AuthUtils.extractEmailFromMagicLink(uri))
    }

    @Test
    fun extractEmailFromMagicLinkWithMalformedBase64ReturnsNull() {
        val uri = Uri.parse("https://simplenote.com/magic?email=!!!notbase64!!!")
        assertNull(AuthUtils.extractEmailFromMagicLink(uri))
    }

    @Test
    fun extractEmailFromMagicLinkWithEmptyEmailParameterReturnsNull() {
        val uri = Uri.parse("https://simplenote.com/magic?email=")
        assertNull(AuthUtils.extractEmailFromMagicLink(uri))
    }

    @Test
    fun magicLinkLoginInvokesAccountStreamsLogInWithToken() {
        val mockRepo = Mockito.mock(AccountRepository::class.java)
        val accountStreamsStatic: MockedStatic<AccountStreams> = Mockito.mockStatic(AccountStreams::class.java)
        try {
            accountStreamsStatic.`when`<AccountRepository> { AccountStreams.accountRepository(context) }
                .thenReturn(mockRepo)

            val uri = Uri.parse("https://simplenote.com/magic?email=dGVzdEBleGFtcGxlLmNvbQ==&token=testToken123")
            AuthUtils.magicLinkLogin(context, uri)

            accountStreamsStatic.verify {
                AccountStreams.logInWithToken(mockRepo, "test@example.com", "testToken123")
            }
        } finally {
            accountStreamsStatic.close()
        }
    }

    @Test
    fun magicLinkLoginIgnoresLinkWithoutToken() {
        val accountStreamsStatic: MockedStatic<AccountStreams> = Mockito.mockStatic(AccountStreams::class.java)
        try {
            val uri = Uri.parse("https://simplenote.com/magic?email=dGVzdEBleGFtcGxlLmNvbQ==")
            AuthUtils.magicLinkLogin(context, uri)

            accountStreamsStatic.verifyNoInteractions()
        } finally {
            accountStreamsStatic.close()
        }
    }

    @Test
    fun magicLinkLoginIgnoresLinkWithoutEmail() {
        val accountStreamsStatic: MockedStatic<AccountStreams> = Mockito.mockStatic(AccountStreams::class.java)
        try {
            val uri = Uri.parse("https://simplenote.com/magic?token=testToken123")
            AuthUtils.magicLinkLogin(context, uri)

            accountStreamsStatic.verifyNoInteractions()
        } finally {
            accountStreamsStatic.close()
        }
    }

    @Test
    fun aRefusedLoginLinkShowsAnError() {
        val mockRepo = Mockito.mock(AccountRepository::class.java)
        Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
            accountStreams.`when`<AccountRepository> { AccountStreams.accountRepository(context) }
                .thenReturn(mockRepo)

            val uri = Uri.parse("https://simplenote.com/magic?email=dGVzdEBleGFtcGxlLmNvbQ==&token=testToken123")
            AuthUtils.magicLinkLogin(context, uri)

            assertEquals(context.getString(R.string.magic_link_general_error), ShadowToast.getTextOfLatestToast())
        }
    }

    @Test
    fun aLogoutGoesOnPastStepsThatFail() {
        val pendingShares = mock<PendingSharesEntryPoint> {
            on { simperium() } doThrow IllegalStateException()
        }
        Mockito.mockStatic(EntryPointAccessors::class.java).use { entryPoints ->
            entryPoints.`when`<PendingSharesEntryPoint> {
                EntryPointAccessors.fromApplication(context, PendingSharesEntryPoint::class.java)
            }.thenReturn(pendingShares)
            Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
                Mockito.mockStatic(AnalyticsTracker::class.java).use { analytics ->
                    analytics.`when`<Unit> { AnalyticsTracker.refreshMetadata(null) }.thenThrow(IllegalStateException())
                    Mockito.mockStatic(WidgetUtils::class.java).use { widgets ->
                        // There is no app lock here, so that step fails too.
                        AuthUtils.logOut(context)

                        accountStreams.verify { AccountStreams.logOut(anyOrNull()) }
                        widgets.verify { WidgetUtils.updateNoteWidgets(context) }
                    }
                }
            }
        }
    }
}
