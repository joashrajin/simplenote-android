package com.automattic.simplenote.networking

import com.automattic.simplenote.utils.AccountNetworkUtils
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import javax.inject.Inject

open class SimpleHttp @Inject constructor(val client: OkHttpClient) {
    fun firePostRequest(
        path: String,
        bodyAsMap: Map<String, Any>
    ): Response {
        val request = Request.Builder()
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .url(AccountNetworkUtils.buildUrl(path))
            .post(AccountNetworkUtils.buildJsonRequestBody(bodyAsMap))
            .build()
        return client
            .newCall(request)
            .execute()
    }
}
