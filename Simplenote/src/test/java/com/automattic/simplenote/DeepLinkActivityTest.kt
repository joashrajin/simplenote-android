package com.automattic.simplenote

import android.content.Intent
import android.net.Uri
import com.automattic.simplenote.screenshottest.ScreenshotAccountRepository
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class DeepLinkActivityTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @After
    fun resetSignedInState() {
        ScreenshotAccountRepository.loggedIn = false
    }

    @Test
    fun signedInMagicLinkForwardsAlreadyLoggedInState() {
        ScreenshotAccountRepository.loggedIn = true
        val deepLinkIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://app.simplenote.com/login?email=dGVzdEBleGFtcGxlLmNvbQ==&auth_code=code")
        )
        val activity = Robolectric.buildActivity(DeepLinkActivity::class.java, deepLinkIntent)
            .create()
            .get()

        val startedIntent = shadowOf(activity).nextStartedActivity

        assertTrue(startedIntent.getBooleanExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, false))
    }
}