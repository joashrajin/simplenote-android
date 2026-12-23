package com.automattic.simplenote.viewmodels

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.automattic.simplenote.utils.AppLog
import com.simperium.util.Logger
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Holds the sign-up request so its result outlives the fragment that started it. The fragment observes
 * [signupUiState] with its view lifecycle, so a result that lands during a configuration change or while
 * the app is in the background is applied once the screen is started again.
 */
class SignupViewModel : ViewModel() {
    private val _signupUiState = MutableLiveData<SignupUiState>(SignupUiState.Waiting)
    val signupUiState: LiveData<SignupUiState> get() = _signupUiState

    fun signup(email: String, request: Request) {
        OkHttpClient()
            .newBuilder()
            .readTimeout(TIMEOUT_SECS, TimeUnit.SECONDS)
            .build()
            .newCall(request)
            .enqueue(buildCallback(email))
    }

    fun resetState() {
        _signupUiState.value = SignupUiState.Waiting
    }

    @VisibleForTesting
    internal fun buildCallback(email: String): Callback {
        return object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                AppLog.add(AppLog.Type.ACCOUNT, "Sign up failure: ${e.message}")
                Logger.log(e.message, e)
                _signupUiState.postValue(SignupUiState.Error)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (it.isSuccessful) {
                        _signupUiState.postValue(SignupUiState.Success(email))
                    } else {
                        AppLog.add(AppLog.Type.ACCOUNT, "Sign up failure: HTTP ${it.code}")
                        _signupUiState.postValue(SignupUiState.Error)
                    }
                }
            }
        }
    }

    private companion object {
        const val TIMEOUT_SECS = 30L
    }
}

sealed class SignupUiState {
    data class Success(val email: String) : SignupUiState()
    object Error : SignupUiState()
    object Waiting : SignupUiState()
}
