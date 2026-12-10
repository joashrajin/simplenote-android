package com.automattic.simplenote.utils

import android.app.Application
import android.text.Editable
import android.text.SpannableStringBuilder
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SearchSnippetFormatterBehaviorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun nullSnippetReturnsEmptySpannableEvenWithContext() {
        var factoryCalled = false
        val formatted = SearchSnippetFormatter.formatString(
            context,
            null,
            SearchSnippetFormatter.SpanFactory {
                factoryCalled = true
                arrayOf(Any())
            },
            R.color.text_title_disabled
        )

        assertEquals("", formatted.toString())
        assertEquals(false, factoryCalled)
    }

    @Test
    fun replacesNewlinesWithSpacesAndHighlightsMultipleMatches() {
        val captured = mutableListOf<String?>()
        val formatted = SearchSnippetFormatter.formatString(
            null,
            "first\n<match>one</match> middle <match>two</match>\nend",
            SearchSnippetFormatter.SpanFactory { content ->
                captured.add(content)
                arrayOf(Any())
            },
            0
        )

        assertEquals("first one middle two end", formatted.toString())
        assertEquals(listOf("one", "two"), captured)
        val spans = formatted.getSpans(0, formatted.length, Any::class.java)
        assertEquals(2, spans.size)
        assertEquals(6, formatted.getSpanStart(spans[0]))
        assertEquals(9, formatted.getSpanEnd(spans[0]))
        assertEquals(17, formatted.getSpanStart(spans[1]))
        assertEquals(20, formatted.getSpanEnd(spans[1]))
    }

    @Test
    fun unclosedOpeningMarkerAloneIsPreservedWithoutSpans() {
        val formatted = SearchSnippetFormatter.formatString(
            null,
            "plain <match> trailing",
            SearchSnippetFormatter.SpanFactory { arrayOf(Any()) },
            0
        )

        assertEquals("plain <match> trailing", formatted.toString())
        assertEquals(0, formatted.getSpans(0, formatted.length, Any::class.java).size)
    }

    @Test
    fun nonNullContextDelegatesChecklistFormattingWithExpectedParameters() {
        val returnedBuilder = SpannableStringBuilder("with checklist")
        mockStatic(ChecklistUtils::class.java).use { checklistUtils ->
            checklistUtils.`when`<Editable> {
                ChecklistUtils.addChecklistSpansForRegexAndColor(
                    eq(context),
                    any(),
                    eq(ChecklistUtils.CHECKLIST_REGEX),
                    eq(R.color.text_title_disabled),
                    eq(true)
                )
            }.thenReturn(returnedBuilder)

            val formatted = SearchSnippetFormatter.formatString(
                context,
                "- [ ] <match>task</match>",
                SearchSnippetFormatter.SpanFactory { arrayOf(Any()) },
                R.color.text_title_disabled
            )

            assertSame(returnedBuilder, formatted)
        }
    }
}
