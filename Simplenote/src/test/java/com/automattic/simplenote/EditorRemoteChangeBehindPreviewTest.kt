package com.automattic.simplenote

import com.automattic.simplenote.models.Note
import com.google.android.material.tabs.TabLayout
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.Executor

/** As [EditorRemoteChangeTest], with the Preview tab in front of the editor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorRemoteChangeBehindPreviewTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun aSaveStillWaitingWhenTheScreenStopsSurvivesAChange() {
        openWithMarkdown()
        val releaseStore = holdStores()
        app.type(" Mine.")
        app.pane().saveNoteNow()
        selectPreview()
        app.controller.pause().stop()

        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        releaseStore()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph. Mine.")
        val streams = ReflectionHelpers.getField<NoteEditorStreams>(app.pane(), "mNoteEditorStreams")
        app.waitUntil("the stopped editor stops hearing of changes") { !streams.isCollectingChanges }
    }

    @Test
    fun aChangeThatArrivesWhileTheReturnIsStillBeingCheckedKeepsTheOneMadeAway() {
        openWithMarkdown()
        selectPreview()
        app.settle()
        app.controller.pause().stop()
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.settle()

        app.changesToEditor.isHolding = true
        app.controller.restart().resume().visible()
        app.idle()
        assertTrue(ReflectionHelpers.getField<Boolean>(app.pane(), "mIsCheckingStoredNote"))
        app.changeElsewhere(editMiddle)
        app.waitUntilReceived()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph, changed.\n\nLast paragraph.")
    }

    @Test
    fun aSecondChangeDuringThatReadIsNotTakenForTyping() {
        openWithMarkdown()
        selectPreview()
        app.settle()
        app.controller.pause().stop()
        app.changeElsewhere({ "$it Typ" })
        app.waitUntilReceived()
        app.settle()
        app.changesToEditor.isHolding = true
        app.controller.restart().resume().visible()
        app.idle()
        // What the return's read delivers: the note as it is before the second change.
        val read = app.notes.get(SyncedEditor.KEY)

        app.changeElsewhereUpToTheMerge { "${it}ing more." }
        assertEquals("$NOTE Typ", read.content)
        ReflectionHelpers.callInstanceMethod<Unit>(
            app.pane(),
            "showStoredNoteChangedWhileAway",
            ReflectionHelpers.ClassParameter.from(Note::class.java, read),
        )
        app.finishChangeElsewhere()
        assertEquals("shown once the merge is stored", "$NOTE Typing more.", app.text())
        app.settle()

        assertEverywhere("$NOTE Typing more.")
    }

    @Test
    fun aReadThatAnswersWhilePausedBehindPreviewIsStillShown() {
        openWithMarkdown()
        selectPreview()
        app.settle()
        app.controller.pause().stop()
        app.changeElsewhere(editTitle)
        app.waitUntilReceived()
        app.settle()
        app.changesToEditor.isHolding = true
        app.controller.restart().resume().visible()
        app.idle()
        app.controller.pause()
        app.settle()

        assertFalse(ReflectionHelpers.getField<Boolean>(app.pane(), "mIsCheckingStoredNote"))
        app.controller.resume()
        app.activity.findViewById<TabLayout>(R.id.tabs).getTabAt(0)!!.select()
        app.settle()
        app.type(" Mine.")
        app.pane().saveNoteNow()
        app.settle()

        assertEverywhere("Big title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph. Mine.")
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    private fun openWithMarkdown() {
        app.open(NOTE)
        app.changeNoteElsewhere({ it.getJSONArray("systemTags").put("markdown") })
        app.waitUntilReceived()
        app.settle()
    }

    private fun selectPreview() {
        app.activity.findViewById<TabLayout>(R.id.tabs).getTabAt(1)!!.select()
        app.idleFor(Duration.ofSeconds(2))
        assertTrue(app.activity.isEditorBehindPreview())
    }

    /** Keeps the bucket from storing what the app saves, until the returned function runs. */
    private fun holdStores(): () -> Unit {
        val pool = ReflectionHelpers.getField<Executor>(app.notes, "mExecutor")
        val held = ArrayList<Runnable>()
        ReflectionHelpers.setField(app.notes, "mExecutor", Executor { held.add(it) })
        return {
            ReflectionHelpers.setField(app.notes, "mExecutor", pool)
            held.forEach(pool::execute)
        }
    }

    private fun assertEverywhere(content: String) {
        assertEquals("on the server", content, app.serverContent())
        assertEquals("in the app", content, app.storedContent())
        assertEquals("in the editor", content, app.text())
    }

    private companion object {
        const val NOTE = "Title\n\nFirst paragraph.\n\nMiddle paragraph.\n\nLast paragraph."
        val editTitle: (String) -> String = { it.replace("Title", "Big title") }
        val editMiddle: (String) -> String = { it.replace("Middle paragraph.", "Middle paragraph, changed.") }

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty("org.bouncycastle.bks.enable_v1")
        }
    }
}
