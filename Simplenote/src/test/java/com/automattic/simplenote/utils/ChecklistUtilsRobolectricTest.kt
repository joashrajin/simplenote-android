package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import android.text.SpannableStringBuilder
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.widgets.CheckableSpan
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Runs on the JVM with Robolectric. A plain JVM test can't run these: the stubbed android.jar
 * returns defaults for resources and spannable text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ChecklistUtilsRobolectricTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun appResourcesAreAvailable() {
        assertEquals("Simplenote", context.getString(R.string.app_name))
    }

    @Test
    fun addChecklistSpansKeepsTextWithoutChecklists() {
        val editable = ChecklistUtils.addChecklistSpansForRegexAndColor(
            context,
            SpannableStringBuilder("Groceries\nmilk, bread"),
            ChecklistUtils.CHECKLIST_REGEX_LINES,
            android.R.color.black,
            false
        )

        assertEquals("Groceries\nmilk, bread", editable.toString())
        assertEquals(0, editable.getSpans(0, editable.length, CheckableSpan::class.java).size)
    }
}
