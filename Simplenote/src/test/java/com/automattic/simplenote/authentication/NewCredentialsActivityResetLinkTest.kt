package com.automattic.simplenote.authentication

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.automattic.simplenote.compose.AuthTags
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

/** No browser is installed here, so each link is read from the "Copy URL" button of the dialog shown instead. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NewCredentialsActivityResetLinkTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun forgotPasswordLinkCarriesTheTypedEmail() {
        val activity = launchLogin()

        composeRule.onNodeWithTag(AuthTags.LINK).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertCopiedLink(activity, "/forgot")
    }

    @Test
    @Config(qualifiers = "ar")
    fun forgotPasswordLinkCarriesTheTypedEmailInArabic() = forgotPasswordLinkCarriesTheTypedEmail()

    @Test
    fun shortPasswordResetLinkCarriesTheTypedEmail() {
        val activity = launchLogin()

        ReflectionHelpers.callInstanceMethod<Any?>(activity, "showDialogErrorLoginReset")
        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

        assertCopiedLink(activity, "/reset")
    }

    @Test
    fun compromisedPasswordResetLinkCarriesTheTypedEmail() {
        val activity = launchLogin()

        ReflectionHelpers.callInstanceMethod<Any?>(activity, "showCompromisedPasswordDialog")
        clickLatestDialogButton(DialogInterface.BUTTON_POSITIVE)

        assertCopiedLink(activity, "/reset")
    }

    private fun launchLogin(): NewCredentialsActivity {
        val intent = Intent(RuntimeEnvironment.getApplication(), NewCredentialsActivity::class.java)
            .putExtra("EXTRA_IS_LOGIN", true)
        val activity = Robolectric.buildActivity(NewCredentialsActivity::class.java, intent).setup().get()
        activity.form.email.setTextAndPlaceCursorAtEnd(EMAIL)
        return activity
    }

    private fun assertCopiedLink(activity: NewCredentialsActivity, path: String) {
        clickLatestDialogButton(DialogInterface.BUTTON_NEUTRAL)
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val link = Uri.parse(clipboard.primaryClip!!.getItemAt(0).text.toString())

        assertEquals(path, link.path!!.trimEnd('/'))
        assertEquals(EMAIL, link.getQueryParameter("email"))
    }

    private fun clickLatestDialogButton(button: Int) {
        shadowOf(Looper.getMainLooper()).idle()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private companion object {
        // Unescaped, the "+" would reach the server as a space.
        const val EMAIL = "first+notes@example.com"
    }
}
