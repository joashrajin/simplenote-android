package com.automattic.simplenote.utils

import android.view.ContextThemeWrapper
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class DialogUtilsTest {
    @Test
    fun emailDialogPadsTheAccentHexToSixDigits() {
        var expectedHex = ""
        val scenario = launchHiltTestActivity()

        scenario.onActivity { activity ->
            // The Matrix style's accent has a leading zero in its red channel, for example #008a20.
            val context = ContextThemeWrapper(activity, R.style.Style_Matrix)
            val accent = ThemeUtils.getColorFromAttribute(context, R.attr.colorAccent) and 0xffffff
            expectedHex = String.format(Locale.US, "%06x", accent)

            // Show only the accent hex, which is the third format argument.
            DialogUtils.showDialogWithEmail(context, "%3\$s")
        }

        assertEquals(6, expectedHex.length)
        onView(withId(android.R.id.message))
            .inRoot(isDialog())
            .check(matches(withText(expectedHex)))

        scenario.close()
    }
}
