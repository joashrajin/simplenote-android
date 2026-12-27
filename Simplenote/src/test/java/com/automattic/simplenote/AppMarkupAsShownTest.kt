package com.automattic.simplenote

import android.app.Application
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import androidx.core.text.HtmlCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * How the markup that the app's screens pass to HtmlCompat is shown, on API 23, where the platform parses less of it,
 * and on a current one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [23, 35])
class AppMarkupAsShownTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun theVerifyEmailSubtitleShowsTheAddressInBold() {
        val shown = show(context.getString(R.string.fullscreen_verify_email_subtitle, EMAIL))

        assertTrue(shown.toString().startsWith("We’ve sent a verification email to $EMAIL."))
        assertCovers(shown, boldSpan(shown), EMAIL)
    }

    @Test
    fun theReviewAccountSubtitleIsTwoParagraphs() {
        val shown = show(context.getString(R.string.fullscreen_review_account_subtitle, EMAIL))

        assertTrue(shown.toString().contains("$EMAIL.\n\nImprovements to account security"))
        assertCovers(shown, boldSpan(shown), EMAIL)
    }

    @Test
    fun theAnalyticsSummaryLinksItsLastWords() {
        val shown = show(
            context.getString(
                R.string.share_analytics_summary,
                "<a href=\"https://automattic.com/cookies\">",
                "</a>"
            )
        )

        val link = shown.getSpans(0, shown.length, URLSpan::class.java).single()
        assertEquals("https://automattic.com/cookies", link.url)
        assertCovers(shown, link, "Learn more")
    }

    @Test
    fun theManualLogInWordsHaveTheLinkColorWhereSpanStylesAreRead() {
        val shown = show(
            context.getString(R.string.signin_login_with_email_manually, "<span style=\"color:#", COLOR, "\">", "</span>")
        )

        assertTrue(shown.toString().endsWith("or you can log in manually."))
        val colors = shown.getSpans(0, shown.length, ForegroundColorSpan::class.java)
        // Before API 24 the platform ignores a span's style, so the words are not colored there.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            assertEquals(0, colors.size)
        } else {
            assertEquals(Color.parseColor("#$COLOR"), colors.single().foregroundColor)
            assertCovers(shown, colors.single(), "log in manually")
        }
    }

    @Test
    fun theAddressToLogInWithIsBoldAndInTheLinkColor() {
        val boldEmail = "<b><font color=\"#$COLOR\">$EMAIL</font></b>"

        val shown = show(context.getString(R.string.login_with_password_message, boldEmail))

        assertEquals("Enter the password for the account $EMAIL", shown.toString())
        assertCovers(shown, boldSpan(shown), EMAIL)
        val color = shown.getSpans(0, shown.length, ForegroundColorSpan::class.java).single()
        assertEquals(Color.parseColor("#$COLOR"), color.foregroundColor)
        assertCovers(shown, color, EMAIL)
    }

    @Test
    fun anAboutQuoteHasItsAuthorOnTheNextLine() {
        val quote = context.resources.getStringArray(R.array.array_about).single { "Churchill" in it }

        assertEquals("All the great things are simple.\n- Winston Churchill", show(quote).toString())
    }

    @Test
    fun aWordPressSiteShowsItsAddressSmallerBelowItsName() {
        // The row's markup, as WordPressDialogFragment puts it together.
        val shown = show("My site<br/><small><span style=\"color:#$COLOR\">example.com</span></small>")

        assertEquals("My site\nexample.com", shown.toString())
        val size = shown.getSpans(0, shown.length, RelativeSizeSpan::class.java).single()
        assertTrue(size.sizeChange < 1f)
        assertCovers(shown, size, "example.com")
    }

    private fun show(markup: String): Spanned = HtmlCompat.fromHtml(markup, HtmlCompat.FROM_HTML_MODE_LEGACY)

    private fun boldSpan(shown: Spanned): StyleSpan =
        shown.getSpans(0, shown.length, StyleSpan::class.java).single { it.style == Typeface.BOLD }

    private fun assertCovers(shown: Spanned, span: Any, words: String) {
        assertEquals(words, shown.substring(shown.getSpanStart(span), shown.getSpanEnd(span)))
    }

    private companion object {
        const val EMAIL = "user@example.com"
        const val COLOR = "3361cc"
    }
}
