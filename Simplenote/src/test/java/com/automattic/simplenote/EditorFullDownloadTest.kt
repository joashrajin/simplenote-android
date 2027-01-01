package com.automattic.simplenote

import android.os.Looper
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** A note that is open in the editor, with text that the server doesn't have, is downloaded again with every note. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorFullDownloadTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    // Whether the editor or the copy gets there first differs from one run to the next.
    @Test
    fun savedTextStaysInTheNoteOrGoesIntoACopy() {
        app.open("line one\n")
        app.disconnect()
        app.type("typed offline")
        idle()

        downloadAgain()

        val kept = app.otherNotes() + app.text()
        assertTrue("$kept", kept.any { "typed offline" in it })
        assertTrue(app.text(), app.text().startsWith("changed elsewhere\nline one\n"))
        // A change made during the download waits for its end, and Simperium sends it again seconds later.
        val started = System.currentTimeMillis()
        while (app.serverContent() != app.text() && System.currentTimeMillis() - started < 20_000) idle()
        assertEquals(app.text(), app.serverContent())
    }

    @Test
    fun textThatIsNotSavedYetIsMergedByTheEditor() {
        app.open("line one\n")
        app.disconnect()
        app.type("typed offline")

        downloadAgain()

        assertEquals("changed elsewhere\nline one\ntyped offline", app.text())
        assertEquals("changed elsewhere\nline one\ntyped offline", app.serverContent())
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    @Test
    fun textTypedOnTopOfSavedTextEndsUpInANote() {
        app.open("line one\n")
        app.disconnect()
        app.type("typed offline")
        idle()
        app.type(" and more")

        downloadAgain()

        val kept = app.otherNotes() + app.text()
        assertTrue("$kept", kept.any { "typed offline and more" in it })
        assertTrue("${app.text()}", "changed elsewhere" in app.text())
    }

    private fun downloadAgain() {
        app.changeWhileDisconnected { it.put("content", "changed elsewhere\nline one\n") }
        app.notes.setChangeVersion("too-old")
        app.reconnect()
        idle()
        app.changesToEditor.release()
        idle()
    }

    private fun idle() = repeat(16) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        Thread.sleep(50)
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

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
