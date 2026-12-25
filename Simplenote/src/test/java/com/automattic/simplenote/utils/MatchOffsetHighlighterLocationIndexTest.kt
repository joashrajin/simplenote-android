package com.automattic.simplenote.utils

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MatchOffsetHighlighterLocationIndexTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val context = ContextThemeWrapper(app, ThemeUtils.getStyle(app))
    private val spanFactory = MatchOffsetHighlighter.SpanFactory { arrayOf(MarkerSpan()) }
    private lateinit var editText: SimplenoteEditText

    private class MarkerSpan

    @Before
    fun setUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        editText = SimplenoteEditText(context)
        activity.setContentView(editText)
        clearMatchedSpans()
    }

    @After
    fun tearDown() {
        clearMatchedSpans()
    }

    @Test
    fun indexedLookupMatchesLegacyImplementationOnAsciiText() {
        val text = "Lorem ipsum dolor sit amet, consectetur adipiscing elit."
        assertFullParity(SpannableString(text), text)
    }

    @Test
    fun indexedLookupMatchesLegacyImplementationOnMultibyteAndEmojiText() {
        val text = "Start café résumé 😀 日本語 मुक्त 🚀🌟 tail"
        assertFullParity(SpannableString(text), text)
    }

    @Test
    fun indexedLookupMatchesLegacyImplementationOnMultipleCollapsedChecklists() {
        val box = ChecklistUtils.CHAR_NO_BREAK_SPACE
        val plainText = buildString {
            append("Header café\n")
            append("- [ ] first résumé 😀 café\n")
            append("  - [x] second 日本語 café\n")
            append("-\t[X] third मुक्त café\n")
            append("-     [ ] fourth 🚀🌟 café")
        }
        val displayText = buildString {
            append("Header café\n")
            append("$box first résumé 😀 café\n")
            append("  $box second 日本語 café\n")
            append("$box third मुक्त café\n")
            append("$box fourth 🚀🌟 café")
        }

        assertFullParity(SpannableString(displayText), plainText)
    }

    @Test
    fun indexedLookupMatchesLegacyImplementationOnEmptyAndTruncatedDisplayText() {
        assertFullParity(SpannableString(""), "")
        assertFullParity(SpannableString(""), "non-empty indexed text")
        assertFullParity(SpannableString("short"), "much longer indexed text with café 😀")
        assertFullParity(SpannableString("café"), "café extra")
    }

    @Test
    fun indexedLookupMatchesLegacyImplementationOnExtremeOutOfBoundsOffsets() {
        val plainText = "é\n- [ ] café 😀"
        val content = SpannableString("é\n${ChecklistUtils.CHAR_NO_BREAK_SPACE} café 😀")
        val index = MatchOffsetHighlighter.LocationIndex.build(content, plainText)
        val totalBytes = plainText.toByteArray(StandardCharsets.UTF_8).size

        val offsets = listOf(Int.MIN_VALUE, -100, -1, 0, totalBytes, totalBytes + 1, totalBytes + 50, Int.MAX_VALUE)
        for (offset in offsets) {
            val expected = legacyGetCharacterLocation(content, plainText, offset)
            assertEquals("LocationIndex mismatch at byteOffset=$offset", expected, index.getCharacterLocation(offset))
            assertEquals(
                "Static getCharacterLocation mismatch at byteOffset=$offset",
                expected,
                MatchOffsetHighlighter.getCharacterLocation(content, plainText, offset)
            )
        }
    }

    @Test
    fun getFirstMatchLocationPreservesParityAcrossValidAndInvalidInputs() {
        val plainText = "é\n- [ ] café 😀 tail"
        val content = SpannableString("é\n${ChecklistUtils.CHAR_NO_BREAK_SPACE} café 😀 tail")
        val index = MatchOffsetHighlighter.LocationIndex.build(content, plainText)

        val cases = listOf(null, "", "1 0", "1 0 bad 4", "1 0 -5 4", "1 0 0 2", "1 0 9 5", "1 0 999 4")
        for (matches in cases) {
            val expected = legacyGetFirstMatchLocation(content, matches, plainText)
            assertEquals("LocationIndex mismatch for matches=$matches", expected, index.getFirstMatchLocation(matches))
            assertEquals(
                "Static getFirstMatchLocation mismatch for matches=$matches",
                expected,
                MatchOffsetHighlighter.getFirstMatchLocation(content, matches, plainText)
            )
        }
    }

    @Test
    fun locationIndexScansContentOnlyOnceAcrossManyLookups() {
        val plainText = "é\n- [ ] café\n- [x] 😀 résumé\n".repeat(40)
        val displayText = plainText.replace("- [ ]", "${ChecklistUtils.CHAR_NO_BREAK_SPACE}")
            .replace("- [x]", "${ChecklistUtils.CHAR_NO_BREAK_SPACE}")
        val toStringCalls = AtomicInteger(0)
        val countingSpannable = object : SpannableStringBuilder(displayText) {
            override fun toString(): String {
                toStringCalls.incrementAndGet()
                return super.toString()
            }
        }

        val index = MatchOffsetHighlighter.LocationIndex.build(countingSpannable, plainText)
        assertEquals("LocationIndex.build should scan content once", 1, toStringCalls.get())

        val totalBytes = plainText.toByteArray(StandardCharsets.UTF_8).size
        for (offset in 0..totalBytes step 7) {
            index.getCharacterLocation(offset)
        }
        assertEquals("Lookups must not rescan content", 1, toStringCalls.get())
    }

    @Test
    fun backgroundHighlightMatchesPublishesLocationIndexAndInvalidatesOnStopAndRemove() {
        val plainText = "é\n- [ ] café 😀"
        val displayText = "é\n${ChecklistUtils.CHAR_NO_BREAK_SPACE} café 😀"
        editText.setText(displayText)
        val highlighter = MatchOffsetHighlighter(spanFactory, editText)

        assertNull(highlighter.locationIndex)

        highlighter.highlightMatches("1 0 9 5", 1, plainText)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        val published = highlighter.locationIndex
        assertNotNull("Expected background highlightMatches to publish LocationIndex", published)
        assertEquals(4, published!!.getCharacterLocation(9))

        highlighter.highlightMatches("1 0 0 2", 1, plainText)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        val republished = highlighter.locationIndex
        assertNotNull(republished)
        assertNotSame("New highlightMatches generation should replace LocationIndex", published, republished)

        highlighter.clearLocationIndex()
        assertNull(highlighter.locationIndex)

        highlighter.highlightMatches("1 0 9 5", 1, plainText)
        awaitWorkerThread(highlighter)
        assertNotNull(highlighter.locationIndex)

        highlighter.stop()
        assertNull("stop() must clear cached LocationIndex", highlighter.locationIndex)

        highlighter.highlightMatches("1 0 9 5", 1, plainText)
        awaitWorkerThread(highlighter)
        assertNotNull(highlighter.locationIndex)

        highlighter.removeMatches()
        assertNull("removeMatches() must clear cached LocationIndex", highlighter.locationIndex)
    }

    @Test
    fun steppingThroughManyUnvisitedMatchesInLongNoteIsOrderOfMagnitudeFasterWithLocationIndex() {
        val matchCount = 500
        val keyword = "café"
        val plainBuilder = StringBuilder(60_000)
        val displayBuilder = StringBuilder(60_000)
        val matchByteOffsets = IntArray(matchCount)
        val expectedCharOffsets = IntArray(matchCount)

        var currentByteOffset = 0
        for (i in 0 until matchCount) {
            val isChecklist = (i % 3 == 0)
            val prefixPlain = if (isChecklist) "- [ ] " else ""
            val prefixDisplay = if (isChecklist) "${ChecklistUtils.CHAR_NO_BREAK_SPACE} " else ""
            val middle = "résumé 😀 日本語 "

            plainBuilder.append(prefixPlain).append(middle)
            displayBuilder.append(prefixDisplay).append(middle)
            currentByteOffset += (prefixPlain + middle).toByteArray(StandardCharsets.UTF_8).size

            matchByteOffsets[i] = currentByteOffset
            expectedCharOffsets[i] = displayBuilder.length

            val tail = "$keyword lorem ipsum dolor sit amet consectetur adipiscing elit\n"
            plainBuilder.append(tail)
            displayBuilder.append(tail)
            currentByteOffset += tail.toByteArray(StandardCharsets.UTF_8).size
        }

        val plainText = plainBuilder.toString()
        val content = SpannableString(displayBuilder.toString())

        // Warm up JIT.
        val warmupIndex = MatchOffsetHighlighter.LocationIndex.build(content, plainText)
        for (i in 0 until 20) {
            assertEquals(expectedCharOffsets[i], warmupIndex.getCharacterLocation(matchByteOffsets[i]))
            assertEquals(expectedCharOffsets[i], legacyGetCharacterLocation(content, plainText, matchByteOffsets[i]))
        }

        val indexedStartNs = System.nanoTime()
        val index = MatchOffsetHighlighter.LocationIndex.build(content, plainText)
        for (i in 0 until matchCount) {
            val actual = index.getCharacterLocation(matchByteOffsets[i])
            assertEquals(expectedCharOffsets[i], actual)
        }
        val indexedElapsedNs = (System.nanoTime() - indexedStartNs).coerceAtLeast(1L)

        val legacyStartNs = System.nanoTime()
        for (i in 0 until matchCount) {
            val actual = legacyGetCharacterLocation(content, plainText, matchByteOffsets[i])
            assertEquals(expectedCharOffsets[i], actual)
        }
        val legacyElapsedNs = (System.nanoTime() - legacyStartNs).coerceAtLeast(1L)

        val speedup = legacyElapsedNs.toDouble() / indexedElapsedNs.toDouble()
        println(
            "LocationIndex benchmark ($matchCount matches, ${plainText.length} chars): " +
                "indexed=${indexedElapsedNs / 1_000_000.0}ms, " +
                "legacy=${legacyElapsedNs / 1_000_000.0}ms, " +
                "speedup=${"%.1f".format(speedup)}x"
        )
        assertTrue(
            "Expected indexed lookup to be at least 10x faster than legacy (got ${"%.1f".format(speedup)}x)",
            speedup >= 10.0
        )
    }

    private fun assertFullParity(content: Spannable, plainText: String) {
        val index = MatchOffsetHighlighter.LocationIndex.build(content, plainText)
        val totalBytes = plainText.toByteArray(StandardCharsets.UTF_8).size
        for (byteOffset in -2..(totalBytes + 2)) {
            val expected = legacyGetCharacterLocation(content, plainText, byteOffset)
            assertEquals(
                "LocationIndex mismatch at byteOffset=$byteOffset",
                expected,
                index.getCharacterLocation(byteOffset)
            )
            assertEquals(
                "Static getCharacterLocation mismatch at byteOffset=$byteOffset",
                expected,
                MatchOffsetHighlighter.getCharacterLocation(content, plainText, byteOffset)
            )
        }
    }

    private fun legacyGetFirstMatchLocation(
        content: Spannable?,
        matches: String?,
        indexedTextContent: String?
    ): Int {
        val byteLocation = MatchOffsetHighlighter.getFirstMatchByteLocation(matches)
        return legacyGetCharacterLocation(content, indexedTextContent, byteLocation)
    }

    private fun legacyGetCharacterLocation(
        content: Spannable?,
        indexedTextContent: String?,
        byteLocation: Int
    ): Int {
        if (indexedTextContent == null || content == null) {
            return 0
        }

        val indexedTextBytes = indexedTextContent.toByteArray(StandardCharsets.UTF_8)
        if (byteLocation < 0 || byteLocation > indexedTextBytes.size) {
            return 0
        }

        val characterLocationPrefix = String(indexedTextBytes, 0, byteLocation, StandardCharsets.UTF_8).length
        val textUpToMatch = indexedTextContent.substring(0, characterLocationPrefix)
        val matcher = LEGACY_CHECKLIST_PATTERN.matcher(textUpToMatch)
        var checklistOffset = 0
        while (matcher.find()) {
            val checklist = matcher.group(2)
            if (checklist != null) {
                checklistOffset += checklist.toByteArray(StandardCharsets.UTF_8).size -
                    LEGACY_CHECKLIST_REPLACEMENT_BYTE_LENGTH
            }
        }

        val displayByteLocation = byteLocation - checklistOffset
        if (displayByteLocation < 0) {
            return 0
        }

        val characterLocation = displayByteLocation +
            MatchOffsetHighlighter.getByteOffset(content, 0, displayByteLocation)
        return if (characterLocation <= content.length) characterLocation else 0
    }

    private fun awaitWorkerThread(highlighter: MatchOffsetHighlighter) {
        val field = MatchOffsetHighlighter::class.java.getDeclaredField("mThread")
        field.isAccessible = true
        (field.get(highlighter) as Thread?)?.join(5000)
    }

    private fun clearMatchedSpans() {
        val field = MatchOffsetHighlighter::class.java.getDeclaredField("mMatchedSpans")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (field.get(null) as MutableList<Any>).clear()
    }

    companion object {
        private val LEGACY_CHECKLIST_PATTERN = Pattern.compile(
            ChecklistUtils.CHECKLIST_REGEX_LINES,
            Pattern.MULTILINE
        )
        private val LEGACY_CHECKLIST_REPLACEMENT_BYTE_LENGTH =
            ChecklistUtils.CHAR_NO_BREAK_SPACE.toString().toByteArray(StandardCharsets.UTF_8).size
    }
}
