package com.automattic.simplenote.authentication

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.text.Spanned
import android.text.style.ClickableSpan
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import com.automattic.simplenote.HiltTestActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Pins today's SignupFragment behaviour (request states, offline dialog and the footer row) before the auth
 * screens move to Compose. The OkHttp client is replaced so no test reaches the signup endpoint.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SignupFragmentCharacterizationTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var scenario: ActivityScenario<HiltTestActivity>

    @Before
    fun setUp() {
        scenario = ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false)
        scenario.onActivity { activity ->
            activity.setContentView(FrameLayout(activity).apply { id = R.id.fragment_container })
            activity.supportFragmentManager.beginTransaction()
                .add(R.id.fragment_container, SignupFragment(), SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG)
                .commitNow()
        }
        ScreenshotHarness.settle()
    }

    @After
    fun tearDown() {
        scenario.close()
    }

    @Test
    fun signupWithNetworkShowsProgressAndPostsToTheSignupEndpoint() {
        setNetworkAvailable(true)
        typeEmail(EMAIL)

        val recorded = recordCall { clickSignup() }
        ScreenshotHarness.settle()

        assertEquals("https://app.simplenote.com/account/request-signup", recorded.request!!.url.toString())
        assertEquals("POST", recorded.request!!.method)
        assertNotNull(recorded.callback)
        scenario.onActivity { activity ->
            val dialogs = progressDialogs(activity)
            assertEquals(1, dialogs.size)
            assertEquals(
                activity.getString(R.string.simperium_dialog_progress_signing_up),
                dialogs.single().requireDialog().findViewById<TextView>(R.id.message).text.toString(),
            )
        }
    }

    @Test
    fun anyHttpResponseShowsTheConfirmationScreenEvenAnError() {
        setNetworkAvailable(true)
        typeEmail(EMAIL)
        val recorded = recordCall { clickSignup() }
        ScreenshotHarness.settle()

        recorded.callback!!.onResponse(recorded.call, response(503))
        ScreenshotHarness.settle()

        scenario.onActivity { activity ->
            val fragmentManager = activity.supportFragmentManager
            val shown = fragmentManager.findFragmentById(R.id.fragment_container)
            assertTrue(shown is ConfirmationFragment)
            assertEquals(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG, shown!!.tag)
            assertEquals(EMAIL, shown.requireArguments().getString("CONFIRMATION_EMAIL_KEY"))
            assertTrue(shown.requireArguments().getBoolean("IS_SIGNUP_KEY"))
            assertEquals(0, fragmentManager.backStackEntryCount)
            assertTrue(progressDialogs(activity).isEmpty())
        }
    }

    @Test
    fun failureShowsTheSignupErrorDialog() {
        setNetworkAvailable(true)
        typeEmail(EMAIL)
        val recorded = recordCall { clickSignup() }
        ScreenshotHarness.settle()

        recorded.callback!!.onFailure(recorded.call, IOException("offline"))
        ScreenshotHarness.settle()

        scenario.onActivity { activity ->
            assertEquals(activity.getString(R.string.dialog_message_signup_error), latestDialogMessage())
            assertTrue(progressDialogs(activity).isEmpty())
            assertTrue(activity.supportFragmentManager.findFragmentById(R.id.fragment_container) is SignupFragment)
        }
    }

    @Test
    fun offlineSignupShowsTheNetworkDialogAndSendsNothing() {
        setNetworkAvailable(false)
        typeEmail(EMAIL)

        val recorded = recordCall { clickSignup() }
        ScreenshotHarness.settle()

        assertNull(recorded.request)
        scenario.onActivity { activity ->
            assertEquals(activity.getString(R.string.simperium_dialog_message_network), latestDialogMessage())
            assertTrue(progressDialogs(activity).isEmpty())
        }
    }

    @Test
    fun footerRowOpensTheTermsPageWhenABrowserIsInstalled() {
        scenario.onActivity { activity ->
            registerBrowser(activity)

            activity.findViewById<TextView>(com.simperium.R.id.text_footer).performClick()

            val started = shadowOf(activity).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, started.action)
            assertEquals(
                Uri.parse(activity.getString(com.simperium.R.string.simperium_footer_signup_url)),
                started.data,
            )
        }
    }

    @Test
    fun footerRowWithoutABrowserShowsTheBrowserErrorDialog() {
        scenario.onActivity { activity ->
            activity.findViewById<TextView>(com.simperium.R.id.text_footer).performClick()

            assertNull(shadowOf(activity).nextStartedActivity)
        }
        ScreenshotHarness.settle()

        scenario.onActivity { activity ->
            assertEquals(activity.getString(R.string.simperium_error_browser), latestDialogMessage())
        }
    }

    @Test
    fun footerIsAWholeRowClickWithNoLinkSpan() {
        scenario.onActivity { activity ->
            val footer = activity.findViewById<TextView>(com.simperium.R.id.text_footer)
            val text = footer.text

            assertTrue(footer.hasOnClickListeners())
            assertNull(footer.movementMethod)
            if (text is Spanned) {
                assertTrue(text.getSpans(0, text.length, ClickableSpan::class.java).isEmpty())
            }
        }
    }

    private fun typeEmail(email: String) {
        scenario.onActivity { activity ->
            activity.findViewById<EditText>(R.id.email_edit_text).setText(email)
        }
        ScreenshotHarness.settle()
    }

    private fun clickSignup() {
        scenario.onActivity { activity -> activity.findViewById<Button>(R.id.button).performClick() }
    }

    private fun registerBrowser(activity: HiltTestActivity) {
        val browse = Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.simperium_url)))
        val browser = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.example.browser"
                name = "com.example.browser.BrowserActivity"
            }
        }
        shadowOf(activity.packageManager).addResolveInfoForIntent(browse, browser)
    }

    private fun latestDialogMessage(): String =
        ShadowDialog.getLatestDialog().findViewById<TextView>(android.R.id.message).text.toString()

    private fun progressDialogs(activity: HiltTestActivity) =
        activity.supportFragmentManager.fragments.filterIsInstance<SimplenoteProgressDialogFragment>()

    private fun setNetworkAvailable(available: Boolean) {
        scenario.onActivity { activity ->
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

    private fun response(code: Int) = Response.Builder()
        .request(Request.Builder().url("https://app.simplenote.com/account/request-signup").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test response")
        .body("".toResponseBody())
        .build()

    private fun recordCall(action: () -> Unit): RecordedCall {
        val recorder = RecordedCall()
        val construction = mockConstruction(OkHttpClient::class.java) { client, _ ->
            val builder = mock<OkHttpClient.Builder>()
            whenever(client.newBuilder()).thenReturn(builder)
            whenever(builder.readTimeout(any<Long>(), any<TimeUnit>())).thenReturn(builder)
            whenever(builder.build()).thenReturn(client)

            val call = mock<Call>()
            recorder.call = call
            whenever(client.newCall(any())).thenAnswer { invocation ->
                recorder.request = invocation.getArgument(0)
                call
            }
            doAnswer { invocation ->
                recorder.callback = invocation.getArgument(0)
                null
            }.`when`(call).enqueue(any())
        }
        try {
            action()
        } finally {
            construction.close()
        }
        return recorder
    }

    private class RecordedCall {
        var call: Call = mock()
        var request: Request? = null
        var callback: Callback? = null
    }

    private companion object {
        const val EMAIL = "ada@example.com"
    }
}
