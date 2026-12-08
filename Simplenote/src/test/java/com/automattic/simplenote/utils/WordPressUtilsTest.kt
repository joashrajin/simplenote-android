package com.automattic.simplenote.utils

import android.app.Application
import android.net.Uri
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.repositories.AccountRepository
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WordPressUtilsTest {
    @Test
    fun missingExpectedAndResponseStateIsRejected() {
        val application = mock(Simplenote::class.java)

        Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
            val result = WordPressUtils.processAuthResponse(
                application,
                authorizationResponse(null),
                null,
                true
            )

            assertFalse(result)
            accountStreams.verifyNoInteractions()
        }

        verifyNoInteractions(application)
    }

    @Test
    fun matchingNonEmptyStateStillAuthorizesUser() {
        val application = mock(Simplenote::class.java)
        val repository = mock(AccountRepository::class.java)

        Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
            accountStreams.`when`<AccountRepository> {
                AccountStreams.accountRepository(application)
            }.thenReturn(repository)

            val result = WordPressUtils.processAuthResponse(
                application,
                authorizationResponse(AUTH_STATE),
                AUTH_STATE,
                true
            )

            assertTrue(result)
            accountStreams.verify {
                AccountStreams.logInWithToken(repository, USER_EMAIL, SIMPERIUM_TOKEN)
            }
        }
    }

    private fun authorizationResponse(state: String?): AuthorizationResponse {
        val configuration = AuthorizationServiceConfiguration(
            Uri.parse("https://public-api.wordpress.com/oauth2/authorize"),
            Uri.parse("https://public-api.wordpress.com/oauth2/token")
        )
        val request = AuthorizationRequest.Builder(
            configuration,
            "test-client",
            ResponseTypeValues.CODE,
            Uri.parse("https://app.simplenote.com/wpcc")
        ).setState(state).build()

        val response = AuthorizationResponse.Builder(request)
            .setAdditionalParameters(
                mapOf(
                    "user" to USER_EMAIL,
                    "token" to SIMPERIUM_TOKEN
                )
            )

        if (state != null) {
            response.setState(state)
        }

        return response.build()
    }

    companion object {
        private const val AUTH_STATE = "app-test-state"
        private const val USER_EMAIL = "user@example.com"
        private const val SIMPERIUM_TOKEN = "simperium-token"
    }
}
