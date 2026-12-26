package com.automattic.simplenote

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.MatchOffsetHighlighter
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorFragmentSearchLocationIndexTest {
    private lateinit var application: Simplenote
    private var controller: ActivityController<NoteEditorActivity>? = null
    private lateinit var content: String
    private lateinit var matchByteOffsets: List<Int>
    private lateinit var matchOffsetsArg: String

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)

        val keyword = "café"
        val keywordBytes = keyword.toByteArray(StandardCharsets.UTF_8).size
        val builder = StringBuilder()
        val offsets = mutableListOf<Int>()
        var bytePos = 0
        for (i in 0 until MATCH_COUNT) {
            val prefix = if (i % 2 == 0) "- [ ] item $i 😀 " else "line $i résumé "
            builder.append(prefix)
            bytePos += prefix.toByteArray(StandardCharsets.UTF_8).size
            offsets.add(bytePos)
            val tail = "$keyword trailing text\n"
            builder.append(tail)
            bytePos += tail.toByteArray(StandardCharsets.UTF_8).size
        }
        content = builder.toString()
        matchByteOffsets = offsets
        matchOffsetsArg = offsets.joinToString(" ") { start -> "1 0 $start $keywordBytes" }

        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = content
        note.save()
        waitUntil("the note is stored") { storedContent() == content }
    }

    // The host is the Settings screen. Without this rule its content is drawn by Compose's process-wide clock, which
    // then stops drawing for the tests that run later.
    @get:Rule
    val compose = createEmptyComposeRule()

    @After
    fun tearDown() {
        runCatching { controller?.pause()?.stop()?.destroy() }
    }

    @Test
    fun steppingAcrossUnvisitedMatchesBuildsLocationIndexAtMostOnce() {
        val fragment = launchEditorAndAwaitLoaded()
        val editText = fragment.requireView().findViewById<SimplenoteEditText>(R.id.note_content)

        // Clear any pre-built index and install a counting Editable so we detect any per-match toString() scans.
        val toStringCalls = AtomicInteger(0)
        val currentText = editText.text.toString()
        editText.setEditableFactory(object : Editable.Factory() {
            override fun newEditable(source: CharSequence): Editable = object : SpannableStringBuilder(source) {
                override fun toString(): String {
                    toStringCalls.incrementAndGet()
                    return super.toString()
                }
            }
        })
        editText.setText(currentText)
        invokePrivate(fragment, "setMatchOffsets", arrayOf(String::class.java), matchOffsetsArg)
        toStringCalls.set(0)

        // Step across every unvisited match.
        for (byteOffset in matchByteOffsets) {
            fragment.scrollToMatch(byteOffset)
        }

        val cachedIndex = fragment.mSearchMatchLocationIndex
        assertNotNull("Expected LocationIndex to be built and cached on demand", cachedIndex)
        assertEquals(
            "Stepping across ${matchByteOffsets.size} unvisited matches must scan displayed text at most once",
            1,
            toStringCalls.get()
        )

        // Subsequent steps reuse the exact same LocationIndex with zero additional scans.
        for (byteOffset in matchByteOffsets.asReversed()) {
            fragment.scrollToMatch(byteOffset)
        }
        assertSame(cachedIndex, fragment.mSearchMatchLocationIndex)
        assertEquals(1, toStringCalls.get())
    }

    @Test
    fun foregroundMatchNavigationReusesLocationIndexPublishedByBackgroundHighlighter() {
        val fragment = launchEditorAndAwaitLoaded()
        val editText = fragment.requireView().findViewById<SimplenoteEditText>(R.id.note_content)
        val highlighter = getHighlighter(fragment)

        val toStringCalls = AtomicInteger(0)
        editText.setEditableFactory(object : Editable.Factory() {
            override fun newEditable(source: CharSequence): Editable = object : SpannableStringBuilder(source) {
                override fun toString(): String {
                    toStringCalls.incrementAndGet()
                    return super.toString()
                }
            }
        })
        invokePrivate(fragment, "setMatchOffsets", arrayOf(String::class.java), matchOffsetsArg)

        highlighter.highlightMatches(matchOffsetsArg, 1, content)
        awaitWorkerThread(highlighter)
        shadowOf(Looper.getMainLooper()).idle()

        val publishedIndex = highlighter.locationIndex
        assertNotNull("Expected highlighter to publish LocationIndex after background run", publishedIndex)
        assertNull(fragment.mSearchMatchLocationIndex)

        toStringCalls.set(0)
        fragment.scrollToMatch(matchByteOffsets.last())

        assertSame(
            "NoteEditorFragment should reuse the LocationIndex built on the background thread",
            publishedIndex,
            fragment.mSearchMatchLocationIndex
        )
        assertEquals("Reusing background LocationIndex must not rescan Editable on main thread", 0, toStringCalls.get())
    }

    @Test
    fun getFirstSearchMatchLocationUsesIndexedPathWhenActivityIsNotNoteEditorActivity() {
        val hostController = Robolectric.buildActivity(PreferencesActivity::class.java).setup()
        try {
            val hostActivity = hostController.get()
            val fragment = NoteEditorFragment().apply {
                arguments = Bundle().apply {
                    putString(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
                    putString(NoteEditorFragment.ARG_MATCH_OFFSETS, matchOffsetsArg)
                }
            }
            hostActivity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment)
                .commitNow()

            waitUntil("hosted fragment loads the note") {
                val editText = fragment.view?.findViewById<SimplenoteEditText>(R.id.note_content)
                editText != null && editText.text.isNotEmpty()
            }
            shadowOf(Looper.getMainLooper()).idle()

            // Clear fragment cache and invoke getFirstSearchMatchLocation directly.
            fragment.mSearchMatchLocationIndex = null
            getHighlighter(fragment).clearLocationIndex()
            getCharacterLocationsCache(fragment).clear()

            val firstLocation = invokePrivate(fragment, "getFirstSearchMatchLocation", emptyArray()) as Int
            val expectedLocation = MatchOffsetHighlighter.getFirstMatchLocation(
                fragment.requireView().findViewById<SimplenoteEditText>(R.id.note_content).text,
                matchOffsetsArg,
                content
            )
            assertEquals(expectedLocation, firstLocation)
            assertNotNull(
                "getFirstSearchMatchLocation must populate cached LocationIndex when activity is not NoteEditorActivity",
                fragment.mSearchMatchLocationIndex
            )
        } finally {
            runCatching { hostController.pause().stop().destroy() }
        }
    }

    @Test
    fun cacheInvalidatesOnClearSearchMatchesSetMatchOffsetsAndRefreshContentAndPreservesOnConfigChange() {
        val fragment = launchEditorAndAwaitLoaded()
        fragment.scrollToMatch(matchByteOffsets.first())
        val initialIndex = fragment.mSearchMatchLocationIndex
        assertNotNull(initialIndex)

        // Configuration change preserves the cached LocationIndex without rebuilding.
        fragment.onConfigurationChanged(Configuration())
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(
            "onConfigurationChanged must preserve cached LocationIndex",
            initialIndex,
            fragment.mSearchMatchLocationIndex
        )

        // setMatchOffsets invalidates the cached LocationIndex.
        invokePrivate(fragment, "setMatchOffsets", arrayOf(String::class.java), matchOffsetsArg)
        assertNull("setMatchOffsets must clear cached LocationIndex", fragment.mSearchMatchLocationIndex)

        // Rebuild via scrollToMatch, then verify refreshContent invalidates it.
        fragment.scrollToMatch(matchByteOffsets.first())
        assertNotNull(fragment.mSearchMatchLocationIndex)
        invokePrivate(
            fragment,
            "refreshContent",
            arrayOf(Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!),
            false,
            false
        )
        assertNull("refreshContent must clear cached LocationIndex", fragment.mSearchMatchLocationIndex)

        // Restore matchOffsets and rebuild via scrollToMatch, then verify clearSearchMatches invalidates it.
        invokePrivate(fragment, "setMatchOffsets", arrayOf(String::class.java), matchOffsetsArg)
        fragment.scrollToMatch(matchByteOffsets.first())
        assertNotNull(fragment.mSearchMatchLocationIndex)
        invokePrivate(fragment, "clearSearchMatches", emptyArray())
        assertNull("clearSearchMatches must clear cached LocationIndex", fragment.mSearchMatchLocationIndex)
        assertNull("clearSearchMatches must clear highlighter LocationIndex", getHighlighter(fragment).locationIndex)
    }

    private fun launchEditorAndAwaitLoaded(): NoteEditorFragment {
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, matchOffsetsArg)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntil("the editor loads the note") {
            val fragment = editorFragmentOrNull()
            val editText = fragment?.view?.findViewById<SimplenoteEditText>(R.id.note_content)
            editText != null && editText.text.isNotEmpty()
        }
        shadowOf(Looper.getMainLooper()).idle()
        return editorFragmentOrNull()!!
    }

    private fun editorFragmentOrNull(): NoteEditorFragment? =
        controller?.get()?.supportFragmentManager?.fragments
            ?.filterIsInstance<NoteEditorFragment>()
            ?.singleOrNull()

    private fun getHighlighter(fragment: NoteEditorFragment): MatchOffsetHighlighter {
        val field = NoteEditorFragment::class.java.getDeclaredField("mHighlighter")
        field.isAccessible = true
        return field.get(fragment) as MatchOffsetHighlighter
    }

    private fun getCharacterLocationsCache(fragment: NoteEditorFragment): android.util.SparseIntArray {
        val field = NoteEditorFragment::class.java.getDeclaredField("mSearchMatchCharacterLocations")
        field.isAccessible = true
        return field.get(fragment) as android.util.SparseIntArray
    }

    private fun invokePrivate(target: Any, name: String, paramTypes: Array<Class<*>>, vararg args: Any?): Any? {
        val method = target.javaClass.getDeclaredMethod(name, *paramTypes)
        method.isAccessible = true
        return method.invoke(target, *args)
    }

    private fun awaitWorkerThread(highlighter: MatchOffsetHighlighter) {
        val field = MatchOffsetHighlighter::class.java.getDeclaredField("mThread")
        field.isAccessible = true
        (field.get(highlighter) as Thread?)?.join(5000)
    }

    private fun storedContent(): String? = runCatching { application.mBuckets.notes.get(NOTE_KEY).content }.getOrNull()

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            if (condition()) {
                return
            }
            Thread.sleep(20)
        }
        throw AssertionError("Timed out waiting until $what")
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "search-location-index-test-note"
        private const val MATCH_COUNT = 40

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
