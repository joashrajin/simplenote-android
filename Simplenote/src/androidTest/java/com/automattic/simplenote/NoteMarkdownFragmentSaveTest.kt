package com.automattic.simplenote

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.launchHiltTestActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class NoteMarkdownFragmentSaveTest : BaseUITest() {
    @Test
    fun savingTheOpenNoteOnABackgroundThreadReRendersThePreview() {
        val note = notesBucket.newObject("markdown-note")
        note.content = "# Original"
        val scenario = launchHiltTestActivity()
        lateinit var fragment: NoteMarkdownFragment

        scenario.onActivity { activity ->
            // No note ID argument: loading by ID reads Simperium's ghost storage, which the
            // test bucket doesn't have. The test sets the open note directly instead.
            fragment = NoteMarkdownFragment()
            activity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment)
                .commitNow()
            setField(fragment, "mNote", note)
            fragment.updateMarkdown("# Original")
        }
        assertEquals("# Original", renderedContent(scenario, fragment))

        // Saves can reach onSaveObject off the main thread, for example from the editor's save task.
        note.content = "# Saved"
        val saveThread = Thread { fragment.onSaveObject(notesBucket, note) }
        saveThread.start()
        saveThread.join()

        // updateMarkdown records the text only after it loads it into the WebView.
        waitUntil("the saved content to be rendered") { renderedContent(scenario, fragment) == "# Saved" }
        scenario.close()
    }

    private fun setField(fragment: NoteMarkdownFragment, name: String, value: Any?) {
        val field = NoteMarkdownFragment::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(fragment, value)
    }

    private fun renderedContent(scenario: ActivityScenario<*>, fragment: NoteMarkdownFragment): String? {
        var content: String? = null
        scenario.onActivity {
            val field = NoteMarkdownFragment::class.java.getDeclaredField("mRenderedContent")
            field.isAccessible = true
            content = field.get(fragment) as String?
        }
        return content
    }

    private fun waitUntil(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) {
                return
            }
            SystemClock.sleep(POLL_MILLIS)
        }
        fail("Timed out waiting for $description")
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
        const val POLL_MILLIS = 100L
    }
}
