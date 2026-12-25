package com.automattic.simplenote.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.DeleteAccountRequestHandler
import com.automattic.simplenote.utils.NetworkUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

sealed interface DeleteAccountUiState {
    data object Idle : DeleteAccountUiState
    data class Confirming(val email: String) : DeleteAccountUiState
    data object Submitting : DeleteAccountUiState
    data class Success(val email: String) : DeleteAccountUiState
    data class Error(val attempt: Int = 1) : DeleteAccountUiState
    data class Offline(val attempt: Int = 1) : DeleteAccountUiState
}

@HiltViewModel
class DeleteAccountViewModel internal constructor(
    private val isNetworkAvailable: () -> Boolean,
    private val makeDeleteAccountRequest: (String?, String?, DeleteAccountRequestHandler) -> Unit,
) : ViewModel() {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        isNetworkAvailable = { NetworkUtils.isNetworkAvailable(context) },
        makeDeleteAccountRequest = AccountNetworkUtils::makeDeleteAccountRequest,
    )

    private val _uiState = MutableStateFlow<DeleteAccountUiState>(DeleteAccountUiState.Idle)
    val uiState: StateFlow<DeleteAccountUiState> = _uiState.asStateFlow()

    private val attemptCounter = AtomicInteger(0)
    private var lastEmail: String? = null
    private var lastToken: String? = null

    fun requestConfirmation(email: String) {
        if (_uiState.value == DeleteAccountUiState.Submitting) {
            return
        }

        AnalyticsTracker.track(
            AnalyticsTracker.Stat.USER_ACCOUNT_DELETE_REQUESTED,
            AnalyticsTracker.CATEGORY_USER,
            "preferences_delete_account_button",
        )
        _uiState.value = DeleteAccountUiState.Confirming(email)
    }

    fun submitDeleteRequest(email: String?, token: String?) {
        if (_uiState.value == DeleteAccountUiState.Submitting) {
            return
        }

        lastEmail = email
        lastToken = token

        if (!isNetworkAvailable()) {
            AppLog.add(AppLog.Type.ACCOUNT, "No connectivity to make request to delete account")
            _uiState.value = DeleteAccountUiState.Offline(attemptCounter.incrementAndGet())
            return
        }

        _uiState.value = DeleteAccountUiState.Submitting

        val handler = object : DeleteAccountRequestHandler {
            override fun onSuccess() {
                AppLog.add(AppLog.Type.ACCOUNT, "Request to delete account was successful")
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.USER_ACCOUNT_DELETE_REQUESTED,
                    AnalyticsTracker.CATEGORY_USER,
                    "delete_account_request_success",
                )
                _uiState.value = DeleteAccountUiState.Success(email.orEmpty())
            }

            override fun onFailure() {
                AppLog.add(AppLog.Type.ACCOUNT, "Failure while calling server to delete account")
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.USER_ACCOUNT_DELETE_REQUESTED,
                    AnalyticsTracker.CATEGORY_USER,
                    "delete_account_request_failure",
                )
                _uiState.value = DeleteAccountUiState.Error(attemptCounter.incrementAndGet())
            }
        }

        try {
            AppLog.add(AppLog.Type.ACCOUNT, "Making request to delete account")
            makeDeleteAccountRequest(email, token, handler)
        } catch (exception: IllegalArgumentException) {
            AppLog.add(
                AppLog.Type.ACCOUNT,
                "Error trying to make request to delete account. Error: " + exception.message,
            )
            _uiState.value = DeleteAccountUiState.Error(attemptCounter.incrementAndGet())
        }
    }

    fun retry() {
        submitDeleteRequest(lastEmail, lastToken)
    }

    fun dismiss() {
        if (_uiState.value != DeleteAccountUiState.Submitting) {
            _uiState.value = DeleteAccountUiState.Idle
        }
    }
}
