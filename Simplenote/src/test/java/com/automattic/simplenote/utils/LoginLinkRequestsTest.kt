package com.automattic.simplenote.utils

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LoginLinkRequestsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After
    fun tearDown() {
        LoginLinkRequests.clear(context)
    }

    @Test
    fun noRecordedRequestIsNotRecent() {
        assertFalse(LoginLinkRequests.isRecentRequest(context, EMAIL, NOW))
    }

    @Test
    fun requestForTheSameEmailWithinTheWindowIsRecent() {
        LoginLinkRequests.record(context, EMAIL, NOW)

        assertTrue(LoginLinkRequests.isRecentRequest(context, EMAIL, NOW + LoginLinkRequests.MAX_REQUEST_AGE_MILLIS))
    }

    @Test
    fun emailsMatchIgnoringCaseAndSurroundingSpaces() {
        LoginLinkRequests.record(context, "  Ada@Example.COM ", NOW)

        assertTrue(LoginLinkRequests.isRecentRequest(context, EMAIL, NOW))
    }

    @Test
    fun requestForADifferentEmailIsNotRecent() {
        LoginLinkRequests.record(context, "someone.else@example.com", NOW)

        assertFalse(LoginLinkRequests.isRecentRequest(context, EMAIL, NOW))
    }

    @Test
    fun requestOlderThanTheWindowIsNotRecent() {
        LoginLinkRequests.record(context, EMAIL, NOW)

        assertFalse(
            LoginLinkRequests.isRecentRequest(context, EMAIL, NOW + LoginLinkRequests.MAX_REQUEST_AGE_MILLIS + 1)
        )
    }

    @Test
    fun requestRecordedInTheFutureIsNotRecent() {
        LoginLinkRequests.record(context, EMAIL, NOW + 1)

        assertFalse(LoginLinkRequests.isRecentRequest(context, EMAIL, NOW))
    }

    @Test
    fun clearForgetsTheRequest() {
        LoginLinkRequests.record(context, EMAIL, NOW)

        LoginLinkRequests.clear(context)

        assertFalse(LoginLinkRequests.isRecentRequest(context, EMAIL, NOW))
    }

    @Test
    fun aRecentRequestForAnyEmailCountsUntilItIsTooOldOrCleared() {
        assertFalse(LoginLinkRequests.hasRecentRequest(context, NOW))

        LoginLinkRequests.record(context, EMAIL, NOW)

        val end = NOW + LoginLinkRequests.MAX_REQUEST_AGE_MILLIS
        assertTrue(LoginLinkRequests.hasRecentRequest(context, end))
        assertFalse(LoginLinkRequests.hasRecentRequest(context, end + 1))

        LoginLinkRequests.clear(context)
        assertFalse(LoginLinkRequests.hasRecentRequest(context, NOW))
    }

    private companion object {
        const val EMAIL = "ada@example.com"
        const val NOW = 1_700_000_000_000L
    }
}
