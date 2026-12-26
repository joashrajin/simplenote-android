// Helper for working with the WordPress.com OAuth and REST API
package com.automattic.simplenote.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.TextUtils
import androidx.annotation.StringRes
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.BuildConfig
import com.automattic.simplenote.R
import com.automattic.simplenote.Simplenote
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

class MissingWordPressTokenException : IOException("Missing WordPress.com token")

data class WordPressOAuthRequest(
    val state: String,
    val request: AuthorizationRequest,
)

sealed class WordPressOAuthResult {
    data object Success : WordPressOAuthResult()
    data class Error(@StringRes val messageRes: Int) : WordPressOAuthResult()
    data object Ignored : WordPressOAuthResult()
}

object WordPressUtils {
    const val OAUTH_ACTIVITY_CODE = 1001

    private const val WP_API_URL = "https://public-api.wordpress.com/rest/v1.1/"
    private const val WPCOM_OAUTH_URL = "https://public-api.wordpress.com/oauth2/"
    private const val WPCOM_OAUTH_REDIRECT_URL = "https://app.simplenote.com/wpcc"

    // Returns true if a WordPress.com token exists in preferences
    @JvmStatic
    fun hasWPToken(context: Context?): Boolean {
        if (context == null) {
            return false
        }

        return !TextUtils.isEmpty(getWPToken(context))
    }

    // Publish a post to a WordPress site via the WordPress.com REST API
    @JvmStatic
    fun publishPost(
        context: Context?,
        url: String,
        title: String,
        content: String,
        status: String,
        callback: Callback,
    ): Call? {
        val wpToken = getWPToken(context)
        if (TextUtils.isEmpty(wpToken)) {
            val failedCall = OkHttpClient().newCall(Request.Builder().url(WP_API_URL).build())
            callback.onFailure(failedCall, MissingWordPressTokenException())
            return null
        }

        val client = OkHttpClient().newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
        val requestBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("title", title)
            .addFormDataPart("content", content)
            .addFormDataPart("status", status)
            .build()
        val request = Request.Builder()
            .url(WP_API_URL + String.format(Locale.ENGLISH, "sites/%s/posts/new", url))
            .header("Authorization", String.format(Locale.ENGLISH, "BEARER %s", wpToken))
            .post(requestBody)
            .build()

        val call = client.newCall(request)
        call.enqueue(callback)
        return call
    }

    // Returns a list of sites that a user has on WordPress.com
    @JvmStatic
    fun getSites(context: Context?, callback: Callback): Call? {
        val wpToken = getWPToken(context)
        if (TextUtils.isEmpty(wpToken)) {
            val failedCall = OkHttpClient().newCall(Request.Builder().url(WP_API_URL + "me/sites").build())
            callback.onFailure(failedCall, MissingWordPressTokenException())
            return null
        }

        val client = OkHttpClient().newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
        val request = Request.Builder()
            .url(WP_API_URL + "me/sites")
            .header("Authorization", String.format(Locale.ENGLISH, "BEARER %s", wpToken))
            .get()
            .build()

        val call = client.newCall(request)
        call.enqueue(callback)
        return call
    }

    // Builds a new WordPress.com authorization request
    @JvmStatic
    fun getWordPressAuthorizationRequestBuilder(): AuthorizationRequest.Builder {
        val serviceConfig = AuthorizationServiceConfiguration(
            Uri.parse("${WPCOM_OAUTH_URL}authorize?scope=global"),
            Uri.parse("${WPCOM_OAUTH_URL}token"),
        )

        val redirectUri = Uri.parse(WPCOM_OAUTH_REDIRECT_URL)

        return AuthorizationRequest.Builder(
            serviceConfig,
            BuildConfig.WPCOM_CLIENT_ID,
            ResponseTypeValues.CODE,
            redirectUri,
        )
    }

    @JvmStatic
    fun createAuthorizationRequest(): WordPressOAuthRequest {
        val state = "app-${UUID.randomUUID()}"
        val request = getWordPressAuthorizationRequestBuilder()
            .setState(state)
            .build()
        return WordPressOAuthRequest(state, request)
    }

    @JvmStatic
    fun handleAuthResult(
        app: Simplenote?,
        data: Intent?,
        authState: String?,
        shouldAuthSimperiumUser: Boolean,
    ): WordPressOAuthResult {
        if (data == null) {
            return WordPressOAuthResult.Ignored
        }

        val authorizationResponse = AuthorizationResponse.fromIntent(data)
        val authorizationException = AuthorizationException.fromIntent(data)

        return when {
            authorizationException != null -> {
                val dataUri = data.data ?: return WordPressOAuthResult.Ignored
                if (StrUtils.isSameStr(dataUri.getQueryParameter("code"), "1")) {
                    WordPressOAuthResult.Error(R.string.wpcom_log_in_error_unverified)
                } else {
                    WordPressOAuthResult.Error(R.string.wpcom_log_in_error_generic)
                }
            }
            authorizationResponse != null -> {
                val authSuccess = processAuthResponse(
                    app,
                    authorizationResponse,
                    authState,
                    shouldAuthSimperiumUser,
                )
                if (authSuccess) {
                    WordPressOAuthResult.Success
                } else {
                    WordPressOAuthResult.Error(R.string.wpcom_log_in_error_generic)
                }
            }
            else -> WordPressOAuthResult.Ignored
        }
    }

    // Process an authorization response from WordPress.com OAuth.
    // Saves tokens and authorizes the local Simperium user if requested
    @JvmStatic
    fun processAuthResponse(
        app: Simplenote?,
        authResponse: AuthorizationResponse,
        authState: String?,
        shouldAuthSimperiumUser: Boolean,
    ): Boolean {
        val userEmail = authResponse.additionalParameters["user"]
        val spToken = authResponse.additionalParameters["token"]
        val wpToken = authResponse.additionalParameters["wp_token"]

        // Sanity checks
        if (app == null || userEmail == null || spToken == null ||
            TextUtils.isEmpty(authState) || TextUtils.isEmpty(authResponse.state) ||
            !StrUtils.isSameStr(authResponse.state, authState)
        ) {
            return false
        }

        if (wpToken != null && !WordPressTokenStore.from(app).setToken(wpToken)) {
            // A failed WordPress token persist must not block Simplenote sign-in;
            // publishing reconnects on next use.
            AppLog.add(AppLog.Type.AUTH, "WordPress token persist failed; continuing sign-in")
        }

        if (!shouldAuthSimperiumUser) {
            return true
        }

        val isSignedIn =
            AccountStreams.logInWithToken(AccountStreams.accountRepository(app), userEmail, spToken)
        if (!isSignedIn && wpToken != null) {
            WordPressTokenStore.from(app).clearTokenWithRetry()
        }

        return isSignedIn
    }

    private fun getWPToken(context: Context?): String? {
        if (context == null) {
            return ""
        }

        return WordPressTokenStore.from(context).getToken()
    }
}
