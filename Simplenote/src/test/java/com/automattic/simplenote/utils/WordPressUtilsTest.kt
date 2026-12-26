package com.automattic.simplenote.utils

import android.app.Application
import android.content.Intent
import android.net.Uri
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.repositories.AccountRepository
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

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
            accountStreams.`when`<Boolean> {
                AccountStreams.logInWithToken(repository, USER_EMAIL, SIMPERIUM_TOKEN)
            }.thenReturn(true)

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

    @Test
    fun aRefusedSignInIsAnError() {
        val application = mock(Simplenote::class.java)
        val repository = mock(AccountRepository::class.java)

        Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
            accountStreams.`when`<AccountRepository> {
                AccountStreams.accountRepository(application)
            }.thenReturn(repository)

            val result = WordPressUtils.handleAuthResult(
                application,
                authorizationResponse(AUTH_STATE).toIntent(),
                AUTH_STATE,
                true
            )

            assertEquals(WordPressOAuthResult.Error(R.string.wpcom_log_in_error_generic), result)
        }
    }

    @Test
    fun theWordPressTokenIsStoredOnlyAfterTheSignIn() {
        val application = mock(Simplenote::class.java)
        val repository = mock(AccountRepository::class.java)
        val tokenStore = mock(WordPressTokenStore::class.java)
        val previousProvider = WordPressTokenStore.provider
        WordPressTokenStore.provider = { tokenStore }
        var isSignInAllowed = false
        val steps = mutableListOf<String>()
        Mockito.`when`(tokenStore.setToken("wp-token")).thenAnswer { steps.add("token") }

        try {
            Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
                accountStreams.`when`<AccountRepository> {
                    AccountStreams.accountRepository(application)
                }.thenReturn(repository)
                accountStreams.`when`<Boolean> {
                    AccountStreams.logInWithToken(repository, USER_EMAIL, SIMPERIUM_TOKEN)
                }.thenAnswer {
                    steps.add("sign in")
                    isSignInAllowed
                }
                val response = authorizationResponse(AUTH_STATE, "wp-token")

                assertFalse(WordPressUtils.processAuthResponse(application, response, AUTH_STATE, true))
                assertEquals(listOf("sign in"), steps)

                steps.clear()
                isSignInAllowed = true
                assertTrue(WordPressUtils.processAuthResponse(application, response, AUTH_STATE, true))
                assertEquals(listOf("sign in", "token"), steps)
            }
        } finally {
            WordPressTokenStore.provider = previousProvider
        }
    }

    @Test
    fun createAuthorizationRequestGeneratesAppUuidStateAndBuildsRequest() {
        Mockito.mockStatic(WordPressUtils::class.java, CALLS_REAL_METHODS).use { wordPressUtils ->
            wordPressUtils.`when`<AuthorizationRequest.Builder> {
                WordPressUtils.getWordPressAuthorizationRequestBuilder()
            }.thenAnswer { testAuthorizationRequestBuilder() }

            val first = WordPressUtils.createAuthorizationRequest()
            val second = WordPressUtils.createAuthorizationRequest()

            assertTrue(first.state.startsWith("app-"))
            UUID.fromString(first.state.removePrefix("app-"))
            assertEquals(first.state, first.request.state)
            assertNotEquals(first.state, second.state)
            assertEquals(second.state, second.request.state)
        }
    }

    @Test
    fun handleAuthResultIgnoresNullData() {
        val application = mock(Simplenote::class.java)

        val result = WordPressUtils.handleAuthResult(application, null, AUTH_STATE, true)

        assertEquals(WordPressOAuthResult.Ignored, result)
        verifyNoInteractions(application)
    }

    @Test
    fun handleAuthResultIgnoresExceptionWithoutDataUri() {
        val application = mock(Simplenote::class.java)
        val data = AuthorizationException.GeneralErrors.NETWORK_ERROR.toIntent()

        val result = WordPressUtils.handleAuthResult(application, data, AUTH_STATE, true)

        assertEquals(WordPressOAuthResult.Ignored, result)
        verifyNoInteractions(application)
    }

    @Test
    fun handleAuthResultIgnoresIntentWithoutResponseOrException() {
        val application = mock(Simplenote::class.java)

        val result = WordPressUtils.handleAuthResult(application, Intent(), AUTH_STATE, true)

        assertEquals(WordPressOAuthResult.Ignored, result)
        verifyNoInteractions(application)
    }

    @Test
    fun handleAuthResultMapsUnverifiedErrorCode() {
        val application = mock(Simplenote::class.java)
        val data = AuthorizationException.GeneralErrors.NETWORK_ERROR.toIntent()
            .setData(Uri.parse("https://app.simplenote.com/wpcc?code=1"))

        val result = WordPressUtils.handleAuthResult(application, data, AUTH_STATE, true)

        assertEquals(WordPressOAuthResult.Error(R.string.wpcom_log_in_error_unverified), result)
        verifyNoInteractions(application)
    }

    @Test
    fun handleAuthResultMapsOtherExceptionCodeToGenericError() {
        val application = mock(Simplenote::class.java)
        val data = AuthorizationException.GeneralErrors.NETWORK_ERROR.toIntent()
            .setData(Uri.parse("https://app.simplenote.com/wpcc?code=2"))

        val result = WordPressUtils.handleAuthResult(application, data, AUTH_STATE, true)

        assertEquals(WordPressOAuthResult.Error(R.string.wpcom_log_in_error_generic), result)
        verifyNoInteractions(application)
    }

    @Test
    fun handleAuthResultMapsFailedProcessAuthResponseToGenericError() {
        val application = mock(Simplenote::class.java)
        val data = authorizationResponse("other-state").toIntent()

        Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
            val result = WordPressUtils.handleAuthResult(application, data, AUTH_STATE, true)

            assertEquals(WordPressOAuthResult.Error(R.string.wpcom_log_in_error_generic), result)
            accountStreams.verifyNoInteractions()
        }
    }

    @Test
    fun handleAuthResultReturnsSuccessAndAuthorizesSimperiumUserWhenRequested() {
        val application = mock(Simplenote::class.java)
        val repository = mock(AccountRepository::class.java)
        val data = authorizationResponse(AUTH_STATE).toIntent()

        Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
            accountStreams.`when`<AccountRepository> {
                AccountStreams.accountRepository(application)
            }.thenReturn(repository)
            accountStreams.`when`<Boolean> {
                AccountStreams.logInWithToken(repository, USER_EMAIL, SIMPERIUM_TOKEN)
            }.thenReturn(true)

            val result = WordPressUtils.handleAuthResult(application, data, AUTH_STATE, true)

            assertEquals(WordPressOAuthResult.Success, result)
            accountStreams.verify {
                AccountStreams.logInWithToken(repository, USER_EMAIL, SIMPERIUM_TOKEN)
            }
        }
    }

    @Test
    fun handleAuthResultReturnsSuccessWithoutAuthorizingSimperiumUserWhenNotRequested() {
        val application = mock(Simplenote::class.java)
        val data = authorizationResponse(AUTH_STATE).toIntent()

        Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
            val result = WordPressUtils.handleAuthResult(application, data, AUTH_STATE, false)

            assertEquals(WordPressOAuthResult.Success, result)
            accountStreams.verifyNoInteractions()
        }
    }

    private fun testAuthorizationRequestBuilder(): AuthorizationRequest.Builder {
        val configuration = AuthorizationServiceConfiguration(
            Uri.parse("https://public-api.wordpress.com/oauth2/authorize"),
            Uri.parse("https://public-api.wordpress.com/oauth2/token")
        )
        return AuthorizationRequest.Builder(
            configuration,
            "test-client",
            ResponseTypeValues.CODE,
            Uri.parse("https://app.simplenote.com/wpcc")
        )
    }

    private fun authorizationResponse(state: String?, wpToken: String? = null): AuthorizationResponse {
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
                listOfNotNull(
                    "user" to USER_EMAIL,
                    "token" to SIMPERIUM_TOKEN,
                    wpToken?.let { "wp_token" to it }
                ).toMap()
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
