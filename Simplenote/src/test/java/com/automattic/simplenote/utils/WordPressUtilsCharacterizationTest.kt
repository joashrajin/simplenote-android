package com.automattic.simplenote.utils

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.Simplenote
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import okhttp3.Call
import okhttp3.Callback
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WordPressUtilsCharacterizationTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun hasWpTokenChecksNullContextAndStoredToken() {
        assertFalse(WordPressUtils.hasWPToken(null))

        val store = WordPressTokenStore.from(context)
        assertFalse(WordPressUtils.hasWPToken(context))

        store.setToken("wp-secret-token")
        assertTrue(WordPressUtils.hasWPToken(context))
    }

    @Test
    fun getSitesAndPublishPostWithoutTokenNotifyCallbackWithFailure() {
        val callback = mock(Callback::class.java)

        assertNull(WordPressUtils.getSites(null, callback))
        assertNull(WordPressUtils.getSites(context, callback))
        assertNull(WordPressUtils.publishPost(null, "site.com", "Title", "Body", "publish", callback))
        assertNull(WordPressUtils.publishPost(context, "site.com", "Title", "Body", "publish", callback))

        verify(callback, times(4)).onFailure(any<Call>(), any<MissingWordPressTokenException>())
    }

    @Test
    fun processAuthResponseRejectsMismatchedStateWithoutAuthorizing() {
        val application = mock(Simplenote::class.java)
        val serviceConfig = AuthorizationServiceConfiguration(
            Uri.parse("https://public-api.wordpress.com/oauth2/authorize"),
            Uri.parse("https://public-api.wordpress.com/oauth2/token"),
        )
        val authRequest = AuthorizationRequest.Builder(
            serviceConfig,
            "client",
            ResponseTypeValues.CODE,
            Uri.parse("https://app.simplenote.com/wpcc"),
        ).setState("expected-state").build()
        val authResponse = AuthorizationResponse.Builder(authRequest)
            .setState("other-state")
            .setAdditionalParameters(mapOf("user" to "u@example.com", "token" to "sp-tok"))
            .build()

        Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
            assertFalse(WordPressUtils.processAuthResponse(application, authResponse, "expected-state", true))
            accountStreams.verifyNoInteractions()
        }
    }
}
