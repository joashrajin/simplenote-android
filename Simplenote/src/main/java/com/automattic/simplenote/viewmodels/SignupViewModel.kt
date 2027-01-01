package com.automattic.simplenote.viewmodels

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.AppLog
import com.simperium.util.Logger
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Holds the sign-up request so its result outlives the fragment that started it. The fragment observes
 * [signupUiState] with its view lifecycle, so a result that lands during a configuration change or while
 * the app is in the background is applied once the screen is started again.
 */
class SignupViewModel : ViewModel() {
    private val _signupUiState = MutableLiveData<SignupUiState>(SignupUiState.Waiting)
    val signupUiState: LiveData<SignupUiState> get() = _signupUiState

    // Not saved in the instance state: a request does not survive the process.
    var isResending = false

    fun signup(email: String, request: Request) {
        val normalizedEmail = email.trim()
        AccountNetworkUtils.createClient()
            .newCall(request)
            .enqueue(buildCallback(normalizedEmail))
    }

    fun resetState() {
        _signupUiState.value = SignupUiState.Waiting
    }

    @VisibleForTesting
    internal fun buildCallback(email: String): Callback {
        val normalizedEmail = email.trim()
        return object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                AppLog.add(AppLog.Type.ACCOUNT, "Sign up failure: ${e.message}")
                Logger.log(e.message, e)
                _signupUiState.postValue(SignupUiState.Error)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (it.isSuccessful) {
                        _signupUiState.postValue(SignupUiState.Success(normalizedEmail))
                    } else {
                        AppLog.add(AppLog.Type.ACCOUNT, "Sign up failure: HTTP ${it.code}")
                        _signupUiState.postValue(SignupUiState.Error)
                    }
                }
            }
        }
    }
}

sealed class SignupUiState {
    data class Success(val email: String) : SignupUiState()
    object Error : SignupUiState()
    object Waiting : SignupUiState()
}
