package com.automattic.simplenote

import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.Calendar

/**
 * Rows that move while the panes change. As a pane comes or goes, the others move to their new places for 300 ms, and
 * are measured but not laid out until then. Only with native graphics does the window count as visible, without which
 * nothing is animated.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = ONE_PANE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TwoPaneListRowsTest {
    private val app = SyncedEditor()
    private val activity get() = app.screen as NotesActivity
    private val list get() = activity.findViewById<RecyclerView>(android.R.id.list)
    private val wrongRows = mutableListOf<List<String>>()

    @After
    fun close() = app.close()

    @Test
    fun aNoteTypedInMovesUpAsTheWindowGetsASecondPane() {
        openList()
        app.controller.pause().stop()
        edit(OTHER, "Second, typed")

        RuntimeEnvironment.setQualifiers(TWO_PANES)
        app.controller.restart().configurationChange()
        activity.onNoteSelected(OTHER, null, false, false)
        app.controller.resume()
        frames()

        assertRows("Second, typed", "First", "Third")
    }

    @Test
    fun aNoteEditedWhileItsRowIsMovingMovesOn() {
        openList()
        turn(TWO_PANES)
        activity.onNoteSelected(OTHER, null, false, false)
        after(50) { edit(OTHER, "Second, typed") }
        after(120) { edit(THIRD, "Third, typed") }
        after(190) { edit(OTHER, "Second, typed again") }
        frames()

        assertRows("Second, typed again", "Third, typed", "First")
    }

    @Test
    fun aSyncedChangeMovesItsRowAsTheWindowGetsASecondPane() {
        openList()
        edit(OTHER, "Second, typed")
        frames()
        app.changesToEditor.isHolding = true
        app.changeNoteElsewhere({ note ->
            note.put("content", "First, synced")
            note.put("modificationDate", System.currentTimeMillis() / 1000 + 60)
        })
        app.waitUntilReceived()

        turn(TWO_PANES)
        activity.onNoteSelected(SyncedEditor.KEY, null, false, false)
        after(50) {
            edit(THIRD, "Third, typed")
            app.changesToEditor.release()
        }
        frames()

        assertRows("First, synced", "Third, typed", "Second, typed")
    }

    // RecyclerView starts a layout pass while it is measured without an exact size, and the next measure goes on with
    // that pass when the panes were not laid out in between. A row that moved meanwhile was then laid out twice.
    @Test
    fun theListIsOnlyMeasuredAtItsExactSizeWhateverChangesItsWidth() {
        openList()
        val steps = mutableListOf<String>()
        val inexact = mutableSetOf<String>()
        list.layoutManager = object : LinearLayoutManager(activity) {
            override fun onMeasure(
                recycler: RecyclerView.Recycler,
                state: RecyclerView.State,
                width: Int,
                height: Int,
            ) {
                val isExact = listOf(width, height).all { View.MeasureSpec.getMode(it) == View.MeasureSpec.EXACTLY }
                if (!isExact) inexact += steps.last()
                super.onMeasure(recycler, state, width, height)
            }
        }
        fun step(name: String, expectedWidth: Int, change: () -> Unit) {
            steps += name
            change()
            frames()
            assertEquals(name, expectedWidth, list.width)
        }

        step("two panes", 255) { turn(TWO_PANES) }
        step("a wider window", 300) { turn("+w1000dp-h533dp") }
        step("a turn that keeps two panes", 180) { turn("w600dp-h900dp-port") }
        step("a row that moves", 180) { edit(OTHER, "Second, typed") }
        step("full screen", 180) { toggleFullScreen() }
        assertTrue(activity.supportFragmentManager.findFragmentByTag(NotesActivity.TAG_NOTE_LIST)!!.isHidden)
        step("a wider window in full screen", 180) { turn("+w1000dp-h700dp") }
        step("the list again", 300) { toggleFullScreen() }
        step("one pane", 533) { turn(ONE_PANE) }

        assertEquals(emptySet<String>(), inexact)
    }

    private fun openList() {
        app.openList("First", OTHER to "Second", THIRD to "Third")
        app.controller.windowFocusChanged(true)
        frames()
        assertRows("First", "Second", "Third")
        // The next layout puts wrong rows right again, so every one is looked at.
        list.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            rows().takeIf { it.distinct().size < it.size }?.let { wrongRows += it }
        }
    }

    private fun turn(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        app.controller.configurationChange()
    }

    private fun toggleFullScreen() {
        val menu = activity.findViewById<Toolbar>(R.id.toolbar).menu
        assertTrue(activity.onOptionsItemSelected(menu.findItem(R.id.menu_sidebar)))
    }

    private var edits = 0

    /** As the editor stores what was typed. */
    private fun edit(key: String, text: String) {
        val note = app.notes.get(key)
        note.content = text
        note.modificationDate = Calendar.getInstance().apply { add(Calendar.SECOND, ++edits) }
        note.save()
        // Stored in the background, and the list has to read it.
        RobolectricTestSync.awaitQuiet(BACKGROUND_QUIET, runMainLooper = false)
        activity.onNotesChanged()
    }

    private fun after(millis: Long, action: () -> Unit) {
        Handler(Looper.getMainLooper()).postDelayed(action, millis)
    }

    /** Lets a second pass, in which the main thread waits for background work, as that takes none of its clock. */
    private fun frames() {
        for (millis in 0L..500L step 20) {
            after(millis) { RobolectricTestSync.awaitQuiet(BACKGROUND_QUIET, runMainLooper = false) }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        RobolectricTestSync.settle()
    }

    private fun assertRows(vararg titles: String) {
        assertEquals(titles.toList(), rows())
        assertEquals("laid out twice", emptyList<List<String>>(), wrongRows)
    }

    // The layout manager leaves out the old rows that fade out.
    private fun rows(): List<String> {
        val manager = list.layoutManager!!
        return (0 until manager.childCount).map {
            manager.getChildAt(it)!!.findViewById<TextView>(R.id.note_title).text.toString()
        }
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val OTHER = "other-note"
        private const val THIRD = "third-note"
        private val BACKGROUND_QUIET = Duration.ofMillis(30)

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

private const val ONE_PANE = "w533dp-h853dp-large-port"
private const val TWO_PANES = "w853dp-h533dp-large-land"
