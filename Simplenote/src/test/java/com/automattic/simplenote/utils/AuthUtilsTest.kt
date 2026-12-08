package com.automattic.simplenote.utils

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.repositories.AccountRepository
import org.junit.Assert.assertEquals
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

    @Test(expected = NullPointerException::class)
    fun extractEmailFromMagicLinkWithMissingEmailParameter() {
        val uri = Uri.parse("https://simplenote.com/magic")
        AuthUtils.extractEmailFromMagicLink(uri)
    }

    @Test(expected = IllegalArgumentException::class)
    fun extractEmailFromMagicLinkWithMalformedBase64() {
        val uri = Uri.parse("https://simplenote.com/magic?email=!!!notbase64!!!")
        AuthUtils.extractEmailFromMagicLink(uri)
    }

    @Test
    fun extractEmailFromMagicLinkWithEmptyEmailParameter() {
        val uri = Uri.parse("https://simplenote.com/magic?email=")
        val email = AuthUtils.extractEmailFromMagicLink(uri)
        assertEquals("", email)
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
}
