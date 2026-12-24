package com.automattic.simplenote

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatButton
import androidx.fragment.app.FragmentActivity
import com.automattic.simplenote.FullScreenDialogFragment.FullScreenDialogController
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.repositories.AccountRepository
import com.automattic.simplenote.repositories.AccountStatus
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.AccountVerificationEmailHandler
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class ReviewAccountVerifyEmailFragmentTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var activity: FragmentActivity

    @Before
    fun setUp() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.Theme_AppCompat_Light)
        activity = controller.setup().get()
    }

    @Test
    fun newBundleStoresSentEmailFlag() {
        assertTrue(
            ReviewAccountVerifyEmailFragment.newBundle(true)
                .getBoolean(ReviewAccountVerifyEmailFragment.EXTRA_SENT_EMAIL),
        )
        assertFalse(
            ReviewAccountVerifyEmailFragment.newBundle(false)
                .getBoolean(ReviewAccountVerifyEmailFragment.EXTRA_SENT_EMAIL),
        )
    }

    @Test
    fun initialViewWhenEmailNotSentShowsReviewAccountState() {
        val fragment = launchFragment(hasSentEmail = false)
        val view = fragment.requireView()

        assertEquals(
            activity.getString(R.string.fullscreen_review_account_title),
            view.findViewById<TextView>(R.id.text_title).text.toString(),
        )
        assertTrue(view.findViewById<TextView>(R.id.text_subtitle).text.toString().contains("user@example.com"))
        assertEquals(View.VISIBLE, view.findViewById<AppCompatButton>(R.id.button_primary).visibility)
        assertEquals(
            activity.getString(R.string.fullscreen_review_account_button_secondary),
            view.findViewById<AppCompatButton>(R.id.button_secondary).text.toString(),
        )
        assertEquals(
            activity.getString(R.string.description_warning),
            view.findViewById<ImageView>(R.id.image).contentDescription.toString(),
        )
    }

    @Test
    fun initialViewWhenEmailSentShowsVerifyEmailState() {
        val fragment = launchFragment(hasSentEmail = true)
        val view = fragment.requireView()

        assertEquals(
            activity.getString(R.string.fullscreen_verify_email_title),
            view.findViewById<TextView>(R.id.text_title).text.toString(),
        )
        assertEquals(View.GONE, view.findViewById<AppCompatButton>(R.id.button_primary).visibility)
        assertEquals(
            activity.getString(R.string.fullscreen_verify_email_button_secondary),
            view.findViewById<AppCompatButton>(R.id.button_secondary).text.toString(),
        )
        assertEquals(
            activity.getString(R.string.description_mail),
            view.findViewById<ImageView>(R.id.image).contentDescription.toString(),
        )
    }

    // The check is posted from onResume, and the page can be gone before it runs.
    @Test
    fun aPageGoneBeforeItsVerificationCheckRunsIsLeftAlone() {
        val fragment = launchFragment(hasSentEmail = false)
        activity.supportFragmentManager.beginTransaction().remove(fragment).commitNow()

        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(fragment.isAdded)
    }

    @Test
    fun confirmWithoutNetworkShowsErrorToastAndReturnsFalse() {
        setNetworkAvailable(false)
        val fragment = launchFragment(hasSentEmail = false)

        val result = fragment.onConfirmClicked(mock<FullScreenDialogController>())

        assertFalse(result)
        assertEquals(activity.getString(R.string.error_network_required), ShadowToast.getTextOfLatestToast())
        assertEquals(View.VISIBLE, fragment.requireView().findViewById<AppCompatButton>(R.id.button_primary).visibility)
    }

    @Test
    fun confirmWithNetworkDisablesActionsAndSwitchesToVerifyEmailUiOnlyOnSuccess() {
        setNetworkAvailable(true)
        val fragment = launchFragment(hasSentEmail = false)
        var capturedHandler: AccountVerificationEmailHandler? = null

        mockStatic(AccountNetworkUtils::class.java).use { networkUtils ->
            networkUtils.`when`<Unit> { AccountNetworkUtils.makeSendVerificationEmailRequest(any(), any()) }
                .doAnswer { invocation ->
                    capturedHandler = invocation.getArgument(1)
                    Unit
                }

            val result = fragment.onConfirmClicked(mock<FullScreenDialogController>())

            assertFalse(result)
            val view = fragment.requireView()
            assertFalse(view.findViewById<AppCompatButton>(R.id.button_primary).isEnabled)
            assertFalse(view.findViewById<AppCompatButton>(R.id.button_secondary).isEnabled)
            assertEquals(View.VISIBLE, view.findViewById<AppCompatButton>(R.id.button_primary).visibility)
            assertEquals(
                activity.getString(R.string.fullscreen_review_account_title),
                view.findViewById<TextView>(R.id.text_title).text.toString(),
            )

            capturedHandler!!.onSuccess("https://app.simplenote.com/verify-email/abc")
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(view.findViewById<AppCompatButton>(R.id.button_primary).isEnabled)
            assertTrue(view.findViewById<AppCompatButton>(R.id.button_secondary).isEnabled)
            assertEquals(View.GONE, view.findViewById<AppCompatButton>(R.id.button_primary).visibility)
            assertEquals(
                activity.getString(R.string.fullscreen_verify_email_title),
                view.findViewById<TextView>(R.id.text_title).text.toString(),
            )
            assertEquals(
                activity.getString(R.string.fullscreen_verify_email_button_secondary),
                view.findViewById<AppCompatButton>(R.id.button_secondary).text.toString(),
            )
        }
    }

    @Test
    fun confirmWithNetworkFailureKeepsCurrentStateReenablesActionsAndShowsError() {
        setNetworkAvailable(true)
        val fragment = launchFragment(hasSentEmail = false)
        var capturedHandler: AccountVerificationEmailHandler? = null

        mockStatic(AccountNetworkUtils::class.java).use { networkUtils ->
            networkUtils.`when`<Unit> { AccountNetworkUtils.makeSendVerificationEmailRequest(any(), any()) }
                .doAnswer { invocation ->
                    capturedHandler = invocation.getArgument(1)
                    Unit
                }

            fragment.onConfirmClicked(mock<FullScreenDialogController>())
            capturedHandler!!.onFailure(RuntimeException("500"), "https://app.simplenote.com/verify-email/abc")
            shadowOf(Looper.getMainLooper()).idle()

            val view = fragment.requireView()
            assertTrue(view.findViewById<AppCompatButton>(R.id.button_primary).isEnabled)
            assertTrue(view.findViewById<AppCompatButton>(R.id.button_secondary).isEnabled)
            assertEquals(View.VISIBLE, view.findViewById<AppCompatButton>(R.id.button_primary).visibility)
            assertEquals(
                activity.getString(R.string.fullscreen_review_account_title),
                view.findViewById<TextView>(R.id.text_title).text.toString(),
            )
            assertEquals(
                activity.getString(R.string.verification_email_send_error),
                ShadowToast.getTextOfLatestToast(),
            )
        }
    }

    @Test
    fun resendWhenAlreadySentShowsToastOnlyAfterSuccess() {
        setNetworkAvailable(true)
        val fragment = launchFragment(hasSentEmail = true)
        var capturedHandler: AccountVerificationEmailHandler? = null

        mockStatic(AccountNetworkUtils::class.java).use { networkUtils ->
            networkUtils.`when`<Unit> { AccountNetworkUtils.makeSendVerificationEmailRequest(any(), any()) }
                .doAnswer { invocation ->
                    capturedHandler = invocation.getArgument(1)
                    Unit
                }

            fragment.onConfirmClicked(mock<FullScreenDialogController>())
            assertEquals(null, ShadowToast.getTextOfLatestToast())

            capturedHandler!!.onSuccess("https://app.simplenote.com/verify-email/abc")
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(activity.getString(R.string.toast_email_sent), ShadowToast.getTextOfLatestToast())
        }
    }

    @Test
    fun dismissTracksAnalyticsAndReturnsFalse() {
        val fragment = launchFragment(hasSentEmail = false)

        mockStatic(AnalyticsTracker::class.java).use { tracker ->
            val result = fragment.onDismissClicked(mock<FullScreenDialogController>())

            assertFalse(result)
            tracker.verify {
                AnalyticsTracker.track(
                    AnalyticsTracker.Stat.VERIFICATION_DISMISSED,
                    AnalyticsTracker.CATEGORY_USER,
                    "verification_dismissed",
                )
            }
        }
    }

    private fun launchFragment(hasSentEmail: Boolean): ReviewAccountVerifyEmailFragment {
        val repo = mock<AccountRepository> {
            on { userEmail() } doReturn "user@example.com"
            onBlocking { verificationStatus() } doReturn AccountStatus.Unverified(hasSentEmail)
        }
        val fragment = ReviewAccountVerifyEmailFragment().apply {
            arguments = ReviewAccountVerifyEmailFragment.newBundle(hasSentEmail)
        }
        mockStatic(AccountStreams::class.java).use { streams ->
            streams.`when`<AccountRepository> { AccountStreams.accountRepository(any()) }.doReturn(repo)
            activity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment)
                .commitNow()
        }
        fragment.onViewCreated(mock<FullScreenDialogController>())
        return fragment
    }

    private fun setNetworkAvailable(available: Boolean) {
        val connectivityManager = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork
        if (available) {
            val capabilities = ShadowNetworkCapabilities.newInstance()
            shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(connectivityManager).setNetworkCapabilities(network, capabilities)
        } else {
            shadowOf(connectivityManager).setNetworkCapabilities(network, null)
        }
    }
}
