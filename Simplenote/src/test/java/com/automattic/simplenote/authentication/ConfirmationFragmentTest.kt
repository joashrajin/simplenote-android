package com.automattic.simplenote.authentication

import android.content.Context
import android.graphics.Typeface
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.os.bundleOf
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class ConfirmationFragmentTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
    }

    @Test
    fun newInstanceWritesTheEmailAndSignUpFlagUnderFixedKeys() {
        val signUp = ConfirmationFragment.newInstance(EMAIL, true)
        val signUpArgs = signUp.requireArguments()
        assertEquals(setOf("CONFIRMATION_EMAIL_KEY", "IS_SIGNUP_KEY"), signUpArgs.keySet())
        assertEquals(EMAIL, signUpArgs.getString("CONFIRMATION_EMAIL_KEY"))
        assertTrue(signUpArgs.getBoolean("IS_SIGNUP_KEY"))

        val logIn = ConfirmationFragment.newInstance(EMAIL, false)
        val logInArgs = logIn.requireArguments()
        assertEquals(EMAIL, logInArgs.getString("CONFIRMATION_EMAIL_KEY"))
        assertFalse(logInArgs.getBoolean("IS_SIGNUP_KEY"))
    }

    @Test
    fun signUpShowsTheEmailConfirmationCopyWithTheEmailInBold() {
        val fragment = attach(ConfirmationFragment.newInstance(EMAIL, true))
        val emailView = fragment.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        assertEquals(
            String.format(context.getString(R.string.email_confirmation_text), EMAIL),
            emailView.text.toString(),
        )
        assertSingleBoldSpan(emailView.text as Spanned, EMAIL)
    }

    @Test
    fun logInShowsTheMagicLinkCopyWithTheEmailInBold() {
        val fragment = attach(ConfirmationFragment.newInstance(EMAIL, false))
        val emailView = fragment.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        assertEquals(
            String.format(context.getString(R.string.magic_link_request_login_dialog), EMAIL),
            emailView.text.toString(),
        )
        assertSingleBoldSpan(emailView.text as Spanned, EMAIL)
    }

    @Test
    fun missingSignUpFlagFallsBackToTheSignUpCopy() {
        val fragment = ConfirmationFragment().apply {
            arguments = bundleOf("CONFIRMATION_EMAIL_KEY" to EMAIL)
        }
        val attached = attach(fragment)
        val emailView = attached.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        assertEquals(
            String.format(context.getString(R.string.email_confirmation_text), EMAIL),
            emailView.text.toString(),
        )
        assertSingleBoldSpan(emailView.text as Spanned, EMAIL)
    }

    @Test
    fun supportLineLinksTheSupportEmailAndIsClickable() {
        val fragment = attach(ConfirmationFragment.newInstance(EMAIL, true))
        val supportView = fragment.requireView().findViewById<TextView>(R.id.support_text)

        assertTrue(supportView.movementMethod is LinkMovementMethod)
        val spanned = supportView.text as Spanned
        assertEquals(
            String.format(context.getString(R.string.support_text), SUPPORT_EMAIL),
            spanned.toString(),
        )
        val links = spanned.getSpans(0, spanned.length, URLSpan::class.java)
        assertEquals(1, links.size)
        assertEquals("mailto:$SUPPORT_EMAIL", links[0].url)
        assertEquals(
            SUPPORT_EMAIL,
            spanned.subSequence(spanned.getSpanStart(links[0]), spanned.getSpanEnd(links[0])).toString(),
        )
    }

    @Test
    fun nullEmailIsRenderedAsEmptyStringInsteadOfLiteralNull() {
        val fragment = attach(ConfirmationFragment.newInstance(null, true))
        val emailView = fragment.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        val expected = String.format(context.getString(R.string.email_confirmation_text), "")
        assertEquals(expected, emailView.text.toString())
        assertFalse(emailView.text.toString().contains("null"))
    }

    @Test
    fun htmlCharactersInEmailAreEscapedAndRenderedLiterallyInBold() {
        val htmlEmail = "a&<b>@example.com"
        val fragment = attach(ConfirmationFragment.newInstance(htmlEmail, true))
        val emailView = fragment.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        assertEquals(
            String.format(context.getString(R.string.email_confirmation_text), htmlEmail),
            emailView.text.toString(),
        )
        assertSingleBoldSpan(emailView.text as Spanned, htmlEmail)
    }

    @Test
    fun missingArgumentsDoNotCrashOrRenderLiteralNull() {
        val fragment = attach(ConfirmationFragment())
        val emailView = fragment.requireView().findViewById<TextView>(R.id.email_confirmation_text)

        val expected = String.format(context.getString(R.string.email_confirmation_text), "")
        assertEquals(expected, emailView.text.toString())
        assertFalse(emailView.text.toString().contains("null"))
    }

    private fun attach(fragment: ConfirmationFragment): ConfirmationFragment {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        val activity = controller.setup().get()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        return fragment
    }

    private fun assertSingleBoldSpan(spanned: Spanned, expectedText: String) {
        val spans = spanned.getSpans(0, spanned.length, StyleSpan::class.java)
            .filter { it.style == Typeface.BOLD }
        assertEquals(1, spans.size)
        val span = spans[0]
        assertEquals(
            expectedText,
            spanned.subSequence(spanned.getSpanStart(span), spanned.getSpanEnd(span)).toString(),
        )
    }

    private companion object {
        const val EMAIL = "alice@example.com"
        const val SUPPORT_EMAIL = "support@simplenote.com"
    }
}
