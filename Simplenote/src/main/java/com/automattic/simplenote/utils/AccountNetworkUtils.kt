package com.automattic.simplenote.utils

import android.os.Build
import android.os.LocaleList
import android.util.Base64
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

object AccountNetworkUtils {
    private const val TIMEOUT_SECS = 30
    private const val HTTP_SCHEME = "https"
    private const val HTTP_HOST = "app.simplenote.com"
    private const val ACCEPT_LANGUAGE = "Accept-Language"

    // URL endpoints
    private const val SIMPLENOTE_DELETE_ACCOUNT = "account/request-delete"
    private const val SIMPLENOTE_SEND_VERIFICATION_EMAIL = "account/verify-email/"

    private val jsonMediaType = "application/json; charset=utf-8".toMediaTypeOrNull()

    @JvmStatic
    fun makeDeleteAccountRequest(email: String?, token: String?, handler: DeleteAccountRequestHandler) {
        val request = buildDeleteAccountRequest(email, token)
        val client = createClient()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                handler.onFailure()
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    // The delete account requests return 200 when the request was processed
                    // successfully. These requests send an email to the user with instructions
                    // to delete the account. This email is valid for 24h. If the user sends
                    // another request for deletion and the previous request is still valid,
                    // the server sends a response with code 202. We take both 200 and 202 as
                    // successful responses. Both codes are handled by isSuccessful()
                    if (it.isSuccessful) {
                        handler.onSuccess()
                    } else {
                        handler.onFailure()
                    }
                }
            }
        })
    }

    @JvmStatic
    fun makeSendVerificationEmailRequest(email: String, handler: AccountVerificationEmailHandler) {
        val encodedEmail = Base64.encodeToString(email.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        createClient()
            .newCall(Request.Builder().url(buildUrl(SIMPLENOTE_SEND_VERIFICATION_EMAIL + encodedEmail)).build())
            .enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val url = call.request().url.toString()
                    handler.onFailure(e, url)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        val url = call.request().url.toString()
                        if (it.code == 200) {
                            handler.onSuccess(url)
                        } else {
                            handler.onFailure(Exception("Error code: ${it.code}"), url)
                        }
                    }
                }
            })
    }

    internal fun buildDeleteAccountRequest(email: String?, token: String?): Request {
        require(!email.isNullOrBlank()) { "Cannot construct delete account request with null or blank email" }
        require(!token.isNullOrBlank()) { "Cannot construct delete account request with null or blank token" }

        val body = buildJsonRequestBody(
            mapOf("username" to email, "token" to token)
        ) {
            "Cannot construct json with supplied email and token: $email, $token"
        }
        return buildPostRequest(SIMPLENOTE_DELETE_ACCOUNT, body)
    }

    internal fun buildJsonRequestBody(
        fields: Map<String, Any?>,
        errorMessage: () -> String = { "Cannot construct json with supplied map: $fields" }
    ): RequestBody {
        val json = JSONObject()
        try {
            fields.forEach { (key, value) -> json.put(key, value) }
        } catch (e: JSONException) {
            throw IllegalArgumentException(errorMessage(), e)
        }
        return json.toString().toRequestBody(jsonMediaType)
    }

    internal fun buildPostRequest(endpoint: String, body: RequestBody): Request = Request.Builder()
        .url(buildUrl(endpoint))
        .post(body)
        .header(ACCEPT_LANGUAGE, getLanguage())
        .build()

    internal fun buildUrl(endpoint: String): HttpUrl = HttpUrl.Builder()
        .scheme(HTTP_SCHEME)
        .host(HTTP_HOST)
        .addPathSegments(endpoint)
        .build()

    internal fun createClient(): OkHttpClient = OkHttpClient()
        .newBuilder()
        .readTimeout(TIMEOUT_SECS.toLong(), TimeUnit.SECONDS)
        .build()

    internal fun getLanguage(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            LocaleList.getDefault().toLanguageTags()
        } else {
            Locale.getDefault().language
        }
    }
}
