package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class SimplenoteLinkifyTest {
    @Test
    fun noteLinkEscapesMarkdownLabelBrackets() {
        assertEquals(
            "[safe\\](https://evil.example)\\[spoof](simplenote://note/note-id)",
            SimplenoteLinkify.getNoteLinkWithTitle("safe](https://evil.example)[spoof", "note-id")
        )
    }

    @Test
    fun noteLinkEscapesBackslashes() {
        assertEquals(
            "[Back\\\\slash](simplenote://note/note-id)",
            SimplenoteLinkify.getNoteLinkWithTitle("Back\\slash", "note-id")
        )
    }

    @Test
    fun noteLinkPreservesPlainTitle() {
        assertEquals(
            "[Roadmap](simplenote://note/abc_123)",
            SimplenoteLinkify.getNoteLinkWithTitle("Roadmap", "abc_123")
        )
    }
}
