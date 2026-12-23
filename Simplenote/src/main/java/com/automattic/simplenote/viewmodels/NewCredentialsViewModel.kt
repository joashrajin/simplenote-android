package com.automattic.simplenote.viewmodels

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.automattic.simplenote.utils.AccountVerificationEmailHandler
import com.automattic.simplenote.utils.AppLog
import com.simperium.client.AuthException
import com.simperium.client.AuthProvider
import com.simperium.client.AuthResponseListener
import com.simperium.client.User

/**
 * Receives the password log-in or sign-up result from Simperium without holding the activity, so a result
 * that arrives after a configuration change is handled by the recreated screen instead of the destroyed one.
 */
class NewCredentialsViewModel : ViewModel() {
    private val _verificationEmailSent = MutableLiveData<Boolean?>()
    val verificationEmailSent: LiveData<Boolean?> get() = _verificationEmailSent

    private val _authResult = MutableLiveData<AuthResult?>()
    val authResult: LiveData<AuthResult?> get() = _authResult

    val authListener: AuthResponseListener = object : AuthResponseListener {
        override fun onFailure(user: User, error: AuthException) {
            _authResult.postValue(AuthResult.Failure(error))
        }

        override fun onSuccess(user: User, userId: String, token: String, provider: AuthProvider) {
            _authResult.postValue(AuthResult.Success(user, userId, token, provider))
        }
    }

    val verificationEmailHandler: AccountVerificationEmailHandler = object : AccountVerificationEmailHandler {
        override fun onSuccess(url: String) {
            AppLog.add(AppLog.Type.AUTH, "Email sent (200 - $url)")
            _verificationEmailSent.postValue(true)
        }

        override fun onFailure(e: Exception, url: String) {
            AppLog.add(AppLog.Type.AUTH, "Verification email error (${e.message} - $url)")
            _verificationEmailSent.postValue(false)
        }
    }

    fun consumeVerificationEmailResult() {
        _verificationEmailSent.value = null
    }

    fun consumeAuthResult() {
        _authResult.value = null
    }

    sealed class AuthResult {
        class Success(
            val user: User,
            val userId: String,
            val token: String,
            val provider: AuthProvider,
        ) : AuthResult()

        class Failure(val error: AuthException) : AuthResult()
    }
}
