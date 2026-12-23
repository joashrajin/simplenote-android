package com.automattic.simplenote.utils

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.content.pm.PackageInfo
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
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
    fun showDialogErrorBrowserRendersExpectedStringsAndCopiesUrl() {
        val activity = createThemedActivity()

        BrowserUtils.showDialogErrorBrowser(activity, TEST_URL)
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(
            activity.getString(R.string.simperium_dialog_title_error_browser),
            dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.text.toString(),
        )
        assertEquals(
            activity.getString(R.string.simperium_error_browser),
            dialog.findViewById<TextView>(android.R.id.message)?.text.toString(),
        )
        assertEquals(
            activity.getString(R.string.simperium_dialog_button_copy_url),
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).text.toString(),
        )
        assertEquals(
            activity.getString(android.R.string.ok),
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).text.toString(),
        )

        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(TEST_URL, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(
            activity.getString(R.string.simperium_error_browser_copy_success),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun showDialogErrorBrowserShowsFailureToastWhenClipboardUnavailable() {
        val activity = createThemedActivity()
        val noClipboardContext = contextWithoutClipboard(activity)

        BrowserUtils.showDialogErrorBrowser(noClipboardContext, TEST_URL)
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            activity.getString(R.string.simperium_error_browser_copy_failure),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun showDialogErrorExceptionRendersExpectedStringsAndCopiesUrl() {
        val activity = createThemedActivity()

        BrowserUtils.showDialogErrorException(activity, TEST_URL)
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(
            activity.getString(R.string.dialog_browser_exception_title),
            dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.text.toString(),
        )
        assertEquals(
            activity.getString(R.string.dialog_browser_exception_message),
            dialog.findViewById<TextView>(android.R.id.message)?.text.toString(),
        )
        assertEquals(
            activity.getString(R.string.dialog_browser_exception_button_copy_url),
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).text.toString(),
        )
        assertEquals(
            activity.getString(android.R.string.ok),
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).text.toString(),
        )

        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(TEST_URL, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(
            activity.getString(R.string.dialog_browser_exception_toast_copy_success),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun showDialogErrorExceptionShowsFailureToastWhenClipboardUnavailable() {
        val activity = createThemedActivity()
        val noClipboardContext = contextWithoutClipboard(activity)

        BrowserUtils.showDialogErrorException(noClipboardContext, TEST_URL)
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            activity.getString(R.string.dialog_browser_exception_toast_copy_failure),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    private fun createThemedActivity(): AppCompatActivity {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        return controller.setup().get()
    }

    private fun contextWithoutClipboard(base: Context): Context {
        return object : ContextWrapper(base) {
            override fun getSystemService(name: String): Any? {
                return if (name == Context.CLIPBOARD_SERVICE) null else super.getSystemService(name)
            }
        }
    }

    private companion object {
        const val TEST_URL = "https://simplenote.com/help"
    }
}
