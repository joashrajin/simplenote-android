package com.automattic.simplenote

import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.random.Random

/**
 * Types in the open note while another device sends one to four changes at a time, at random moments from a fixed seed:
 * before and after the editor shows the last ones, and around its saves. Every word typed here and every word of the
 * other device has to be in a note at the end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorRemoteChangeRandomTest {
    private val app = SyncedEditor()
    private val random = Random(SEED)
    private val typed = ArrayList<String>()
    private val remote = ArrayList<String>()

    @After
    fun close() = app.close()

    @Test
    fun noWordIsLost() {
        app.open((0 until LINES).joinToString("\n") { "line$it." })

        repeat(ROUNDS) { round ->
            repeat(random.nextInt(1, 6)) { step(round) }
            app.waitUntilReceived()
        }
        app.settle()

        val server = app.serverContent()!!
        assertEquals("the app has what the server has", server, app.storedContent())
        assertEquals("the editor has what the server has", server, app.text())

        val everything = listOf(server) + app.otherNotes()
        val lostTyped = typed.filter { word -> everything.none { word in it } }
        val lostRemote = remote.filter { word -> everything.none { word in it } }
        assertEquals("typed words lost, seed $SEED, note: $server", emptyList<String>(), lostTyped)
        assertEquals("remote words lost, seed $SEED, note: $server", emptyList<String>(), lostRemote)
        assertTrue("words were typed and received", typed.size > ROUNDS && remote.size > ROUNDS)
    }

    private fun step(round: Int) {
        when (random.nextInt(8)) {
            0, 1, 2 -> type()
            3, 4 -> receive()
            // The editor hears of changes late, or catches up.
            5 -> if (app.changesToEditor.isHolding) app.changesToEditor.release() else app.changesToEditor.isHolding = true
            6 -> app.idle()
            // The autosave comes due.
            else -> app.idleFor(Duration.ofSeconds(3))
        }
        if (round % ROUNDS_PER_CATCH_UP == 0) app.changesToEditor.release()
    }

    /** A word at the end of a random line, which may also be the line another device writes to. */
    private fun type() {
        val word = "t${typed.size}x"
        typed.add(word)
        val editable = app.editor().text!!
        app.typeAt(endOfLine(editable.toString()), " $word")
    }

    /** One to four changes in one message, each a word at the start of a random line. */
    private fun receive() {
        val edits = List(random.nextInt(1, 5)) {
            val word = "r${remote.size}x"
            remote.add(word)
            val line = random.nextInt(LINES)
            val edit: (String) -> String = { content -> content.replaceFirst("line$line.", "$word line$line.") }
            edit
        }
        app.changeElsewhere(*edits.toTypedArray())
    }

    private fun endOfLine(text: String): Int {
        val ends = text.indices.filter { text[it] == '\n' } + text.length
        return ends[random.nextInt(ends.size)]
    }

    companion object {
        private const val SEED = 489
        private const val LINES = 12
        private const val ROUNDS = 150
        private const val ROUNDS_PER_CATCH_UP = 7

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
