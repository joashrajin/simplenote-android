package com.automattic.simplenote.utils

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.repositories.AccountRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import android.app.Application
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
