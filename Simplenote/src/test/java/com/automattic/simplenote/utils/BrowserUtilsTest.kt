package com.automattic.simplenote.utils

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowWebView

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class BrowserUtilsTest {

    @Before
    fun setUp() {
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    @Test
    fun isWebViewInstalledWhenInstalled() {
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
        assertTrue(BrowserUtils.isWebViewInstalled(ApplicationProvider.getApplicationContext()))
    }

    @Test
    fun isWebViewInstalledWhenNotInstalled() {
        ShadowWebView.setCurrentWebViewPackage(null)
        assertFalse(BrowserUtils.isWebViewInstalled(ApplicationProvider.getApplicationContext()))
    }

    @Test
    fun isWebViewInstalledCachesResult() {
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
        assertTrue(BrowserUtils.isWebViewInstalled(ApplicationProvider.getApplicationContext()))

        // Subsequent call with modified shadow package should still return cached result
        ShadowWebView.setCurrentWebViewPackage(null)
        assertTrue(BrowserUtils.isWebViewInstalled(ApplicationProvider.getApplicationContext()))
    }

    @Test
    fun isWebViewInstalledDoesNotCacheNegativeResult() {
        ShadowWebView.setCurrentWebViewPackage(null)
        assertFalse(BrowserUtils.isWebViewInstalled(ApplicationProvider.getApplicationContext()))

        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
        assertTrue(BrowserUtils.isWebViewInstalled(ApplicationProvider.getApplicationContext()))
    }

    @Test
    fun launchBrowserOrShowErrorLaunchesHttpAndHttpsWithBrowsableCategory() {
        val activity = createActivityWithBrowser()
        val validUrls = listOf(
            "http://example.com/page",
            "https://example.com/page",
            "HTTP://EXAMPLE.COM/path",
            "HTTPS://EXAMPLE.COM/path?a=1",
        )

        validUrls.forEach { url ->
            BrowserUtils.launchBrowserOrShowError(activity, url)

            val started = shadowOf(activity.application).nextStartedActivity
            assertNotNull("Expected activity launch for $url", started)
            assertEquals(Intent.ACTION_VIEW, started.action)
            assertEquals(Uri.parse(url), started.data)
            assertTrue("Expected CATEGORY_BROWSABLE for $url", started.hasCategory(Intent.CATEGORY_BROWSABLE))
        }
    }

    @Test
    fun launchBrowserOrShowErrorRejectsDisallowedAndBlankSchemes() {
        val activity = createActivityWithBrowser()
        val blockedUrls = listOf(
            null,
            "",
            "   ",
            "simplenote://login?email=dGVzdEBleGFtcGxlLmNvbQ==&token=inert-marker",
            "simplenote://auth?token=inert-marker",
            "file:///data/data/com.automattic.simplenote/shared_prefs/test.xml",
            "content://com.automattic.simplenote.provider/notes/1",
            "customscheme://inert-marker",
            "javascript:alert(1)",
            "example.com/no-scheme",
        )

        blockedUrls.forEach { url ->
            ShadowDialog.reset()
            BrowserUtils.launchBrowserOrShowError(activity, url)
            shadowOf(Looper.getMainLooper()).idle()

            assertNull("Must not start activity for $url", shadowOf(activity.application).nextStartedActivity)
            assertNotNull("Expected error dialog for $url", ShadowDialog.getLatestDialog())
        }
    }

    @Test
    fun launchBrowserOrShowErrorHandlesActivityNotFoundException() {
        val activity = createActivityWithBrowser()
        activity.startActivityError = ActivityNotFoundException("No handler")

        BrowserUtils.launchBrowserOrShowError(activity, "https://example.com")
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(shadowOf(activity.application).nextStartedActivity)
        assertNotNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun launchBrowserOrShowErrorHandlesSecurityException() {
        val activity = createActivityWithBrowser()
        activity.startActivityError = SecurityException("Permission denied")

        BrowserUtils.launchBrowserOrShowError(activity, "https://example.com")
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(shadowOf(activity.application).nextStartedActivity)
        assertNotNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun launchBrowserOrShowErrorShowsBrowserErrorWhenNoBrowserInstalled() {
        val activity = Robolectric.buildActivity(TestBrowserActivity::class.java).setup().get()

        BrowserUtils.launchBrowserOrShowError(activity, "https://example.com")
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(shadowOf(activity.application).nextStartedActivity)
        assertNotNull(ShadowDialog.getLatestDialog())
    }

    private fun createActivityWithBrowser(): TestBrowserActivity {
        val activity = Robolectric.buildActivity(TestBrowserActivity::class.java).setup().get()
        shadowOf(activity.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.simperium_url))),
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = "com.example.browser"
                    name = "com.example.browser.Browser"
                }
            },
        )
        return activity
    }

    class TestBrowserActivity : AppCompatActivity() {
        var startActivityError: RuntimeException? = null

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Simplestyle)
            super.onCreate(savedInstanceState)
        }

        override fun startActivity(intent: Intent) {
            startActivityError?.let { throw it }
            super.startActivity(intent)
        }

        override fun startActivity(intent: Intent, options: Bundle?) {
            startActivityError?.let { throw it }
            super.startActivity(intent, options)
        }
    }
}
