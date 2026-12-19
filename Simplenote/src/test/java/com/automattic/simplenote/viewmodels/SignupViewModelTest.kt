package com.automattic.simplenote.viewmodels

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import okhttp3.Call
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SignupViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @Test
    fun deliveredResponseIsClosedAndReportedAsSuccess() {
        val viewModel = SignupViewModel()
        val body: ResponseBody = mock()

        viewModel.buildCallback(EMAIL).onResponse(mock<Call>(), response(body))

        verify(body).close()
        assertEquals(SignupUiState.Success(EMAIL), viewModel.signupUiState.value)
    }

    @Test
    fun failureIsReportedAsError() {
        val viewModel = SignupViewModel()

        viewModel.buildCallback(EMAIL).onFailure(mock<Call>(), IOException("timeout"))

        assertEquals(SignupUiState.Error, viewModel.signupUiState.value)
    }

    @Test
    fun resetStateReturnsToWaiting() {
        val viewModel = SignupViewModel()
        viewModel.buildCallback(EMAIL).onResponse(mock<Call>(), response(mock()))

        viewModel.resetState()

        assertEquals(SignupUiState.Waiting, viewModel.signupUiState.value)
    }

    private fun response(body: ResponseBody): Response = Response.Builder()
        .request(Request.Builder().url("https://app.simplenote.com/account/request-signup").build())
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(body)
        .build()

    private companion object {
        const val EMAIL = "test@example.com"
    }
}
