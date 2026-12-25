package com.automattic.simplenote.viewmodels

import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.DeleteAccountRequestHandler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic

class DeleteAccountViewModelTest {
    private lateinit var analytics: MockedStatic<AnalyticsTracker>
    private lateinit var appLog: MockedStatic<AppLog>

    @Before
    fun setUp() {
        analytics = mockStatic(AnalyticsTracker::class.java)
        appLog = mockStatic(AppLog::class.java)
    }

    @After
    fun tearDown() {
        appLog.close()
        analytics.close()
    }

    @Test
    fun requestConfirmationTracksEventAndEmitsConfirmingState() {
        val viewModel = DeleteAccountViewModel(
            isNetworkAvailable = { true },
            makeDeleteAccountRequest = { _, _, _ -> },
        )

        assertEquals(DeleteAccountUiState.Idle, viewModel.uiState.value)

        viewModel.requestConfirmation(EMAIL)

        assertEquals(DeleteAccountUiState.Confirming(EMAIL), viewModel.uiState.value)
        analytics.verify {
            AnalyticsTracker.track(
                Stat.USER_ACCOUNT_DELETE_REQUESTED,
                AnalyticsTracker.CATEGORY_USER,
                "preferences_delete_account_button",
            )
        }
    }

    @Test
    fun submitDeleteRequestSuccessEmitsSubmittingThenSuccess() {
        var capturedHandler: DeleteAccountRequestHandler? = null
        val viewModel = DeleteAccountViewModel(
            isNetworkAvailable = { true },
            makeDeleteAccountRequest = { email, token, handler ->
                assertEquals(EMAIL, email)
                assertEquals(TOKEN, token)
                capturedHandler = handler
            },
        )

        viewModel.submitDeleteRequest(EMAIL, TOKEN)

        assertEquals(DeleteAccountUiState.Submitting, viewModel.uiState.value)
        appLog.verify { AppLog.add(AppLog.Type.ACCOUNT, "Making request to delete account") }

        capturedHandler!!.onSuccess()

        assertEquals(DeleteAccountUiState.Success(EMAIL), viewModel.uiState.value)
        appLog.verify { AppLog.add(AppLog.Type.ACCOUNT, "Request to delete account was successful") }
        analytics.verify {
            AnalyticsTracker.track(
                Stat.USER_ACCOUNT_DELETE_REQUESTED,
                AnalyticsTracker.CATEGORY_USER,
                "delete_account_request_success",
            )
        }
    }

    @Test
    fun submitDeleteRequestFailureEmitsErrorAndTracksFailure() {
        var capturedHandler: DeleteAccountRequestHandler? = null
        val viewModel = DeleteAccountViewModel(
            isNetworkAvailable = { true },
            makeDeleteAccountRequest = { _, _, handler -> capturedHandler = handler },
        )

        viewModel.submitDeleteRequest(EMAIL, TOKEN)
        capturedHandler!!.onFailure()

        assertTrue(viewModel.uiState.value is DeleteAccountUiState.Error)
        appLog.verify { AppLog.add(AppLog.Type.ACCOUNT, "Failure while calling server to delete account") }
        analytics.verify {
            AnalyticsTracker.track(
                Stat.USER_ACCOUNT_DELETE_REQUESTED,
                AnalyticsTracker.CATEGORY_USER,
                "delete_account_request_failure",
            )
        }
    }

    @Test
    fun submitDeleteRequestWhileOfflineEmitsOfflineWithoutNetworkCall() {
        var callCount = 0
        val viewModel = DeleteAccountViewModel(
            isNetworkAvailable = { false },
            makeDeleteAccountRequest = { _, _, _ -> callCount++ },
        )

        viewModel.submitDeleteRequest(EMAIL, TOKEN)

        assertEquals(0, callCount)
        assertTrue(viewModel.uiState.value is DeleteAccountUiState.Offline)
        appLog.verify { AppLog.add(AppLog.Type.ACCOUNT, "No connectivity to make request to delete account") }
    }

    @Test
    fun submitDeleteRequestCatchesIllegalArgumentExceptionAndEmitsError() {
        val viewModel = DeleteAccountViewModel(
            isNetworkAvailable = { true },
            makeDeleteAccountRequest = { _, _, _ -> throw IllegalArgumentException("missing token") },
        )

        viewModel.submitDeleteRequest(EMAIL, null)

        assertTrue(viewModel.uiState.value is DeleteAccountUiState.Error)
        appLog.verify {
            AppLog.add(
                AppLog.Type.ACCOUNT,
                "Error trying to make request to delete account. Error: missing token",
            )
        }
    }

    @Test
    fun retryFromOfflineAndErrorResubmitsWithStoredCredentials() {
        var online = false
        var calls = 0
        var lastHandler: DeleteAccountRequestHandler? = null
        val viewModel = DeleteAccountViewModel(
            isNetworkAvailable = { online },
            makeDeleteAccountRequest = { email, token, handler ->
                calls++
                assertEquals(EMAIL, email)
                assertEquals(TOKEN, token)
                lastHandler = handler
            },
        )

        viewModel.submitDeleteRequest(EMAIL, TOKEN)
        val firstOffline = viewModel.uiState.value
        assertTrue(firstOffline is DeleteAccountUiState.Offline)
        assertEquals(0, calls)

        // Retrying while still offline emits a fresh Offline state so UI can re-show the dialog.
        viewModel.retry()
        val secondOffline = viewModel.uiState.value
        assertTrue(secondOffline is DeleteAccountUiState.Offline)
        assertNotEquals(firstOffline, secondOffline)
        assertEquals(0, calls)

        // Reconnecting and retrying submits the request.
        online = true
        viewModel.retry()
        assertEquals(DeleteAccountUiState.Submitting, viewModel.uiState.value)
        assertEquals(1, calls)

        // Failure followed by retry resubmits and succeeds.
        lastHandler!!.onFailure()
        assertTrue(viewModel.uiState.value is DeleteAccountUiState.Error)

        viewModel.retry()
        assertEquals(DeleteAccountUiState.Submitting, viewModel.uiState.value)
        assertEquals(2, calls)

        lastHandler.onSuccess()
        assertEquals(DeleteAccountUiState.Success(EMAIL), viewModel.uiState.value)
    }

    @Test
    fun duplicateRequestsWhileSubmittingAreIgnored() {
        var calls = 0
        val viewModel = DeleteAccountViewModel(
            isNetworkAvailable = { true },
            makeDeleteAccountRequest = { _, _, _ -> calls++ },
        )

        viewModel.submitDeleteRequest(EMAIL, TOKEN)
        viewModel.submitDeleteRequest(EMAIL, TOKEN)
        viewModel.retry()
        viewModel.requestConfirmation(EMAIL)
        viewModel.dismiss()

        assertEquals(1, calls)
        assertEquals(DeleteAccountUiState.Submitting, viewModel.uiState.value)
    }

    @Test
    fun dismissReturnsToIdleFromNonSubmittingStates() {
        var lastHandler: DeleteAccountRequestHandler? = null
        val viewModel = DeleteAccountViewModel(
            isNetworkAvailable = { true },
            makeDeleteAccountRequest = { _, _, handler -> lastHandler = handler },
        )

        viewModel.requestConfirmation(EMAIL)
        viewModel.dismiss()
        assertEquals(DeleteAccountUiState.Idle, viewModel.uiState.value)

        viewModel.submitDeleteRequest(EMAIL, TOKEN)
        lastHandler!!.onFailure()
        viewModel.dismiss()
        assertEquals(DeleteAccountUiState.Idle, viewModel.uiState.value)
    }

    private companion object {
        const val EMAIL = "user@example.com"
        const val TOKEN = "token-123"
    }
}
