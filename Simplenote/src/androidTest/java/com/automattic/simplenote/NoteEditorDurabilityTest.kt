package com.automattic.simplenote

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import com.automattic.simplenote.di.AppEntryPoint
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.widgets.SimplenoteEditText
import com.simperium.client.Bucket
import com.simperium.client.RemoteChange
import com.simperium.util.JSONDiff
import dagger.hilt.android.EntryPointAccessors
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private const val SETTLE_MILLIS = 1500L
private const val POLL_ATTEMPTS = 50
private const val POLL_INTERVAL_MILLIS = 100L
private const val TYPE_POLL_MILLIS = 10L
private const val TYPE_TIMEOUT_MILLIS = 5000L
private const val REMOTE_CLIENT_ID = "remote-durability-test"

/**
 * Checks that NoteEditorFragment keeps the user's edits in the three situations most likely to lose them: leaving
 * the app right after typing, switching notes while the autosave is still pending, and a remote change arriving
 * while the note is being edited. The remote change goes through Simperium's own [Bucket.applyRemoteChange], so the
 * editor's onBeforeUpdateObject hook and Simperium's merge run exactly as they do when a change arrives from the
 * server.
 *
 * Like [NoteEditorKeyboardDismissalTest], this needs the production application and is skipped under the default
 * Hilt runner. Run it with the production runner:
 *
 * ```
 * ./gradlew :Simplenote:assembleDebug :Simplenote:assembleDebugAndroidTest -PscreenshotInstrumentation
 * adb install -r -t Simplenote/build/outputs/apk/debug/Simplenote-debug.apk
 * adb install -r -t Simplenote/build/outputs/apk/androidTest/debug/Simplenote-debug-androidTest.apk
 * adb shell am instrument -w -e class com.automattic.simplenote.NoteEditorDurabilityTest \
 *     com.automattic.simplenote.debug.test/com.automattic.simplenote.ScreenshotAppRunner
 * ```
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class NoteEditorDurabilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var notesBucket: Bucket<Note>
    private var scenario: ActivityScenario<NoteEditorActivity>? = null
    private val createdKeys = mutableListOf<String>()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        assumeTrue("Needs the production Simplenote application (ScreenshotAppRunner)", app is Simplenote)
        notesBucket = EntryPointAccessors.fromApplication(app, AppEntryPoint::class.java).notesBucket()
    }

    @After
    fun tearDown() {
        scenario?.close()
        instrumentation.runOnMainSync {
            listOf(Stage.CREATED, Stage.STARTED, Stage.RESUMED, Stage.PAUSED, Stage.STOPPED)
                .flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }
                .filterIsInstance<NoteEditorActivity>()
                .forEach { it.finish() }
        }
        createdKeys.forEach { key -> runCatching { notesBucket.get(key).delete() } }
    }

    @Test
    fun editsTypedJustBeforeLeavingTheAppAreSaved() {
        val note = createLocalNote("Leave the app\nFirst line")
        openEditor(note.simperiumKey)

        typeAtEnd(" typed right before leaving")
        device.pressHome()

        assertSavedContent(note.simperiumKey, "Leave the app\nFirst line typed right before leaving")
    }

    @Test
    fun switchingNotesWithAPendingAutosaveKeepsBothNotesIntact() {
        val first = createLocalNote("First note\nOriginal")
        val second = createLocalNote("Second note\nUntouched")
        openEditor(first.simperiumKey)

        typeAtEnd(" edited")
        instrumentation.runOnMainSync { editorFragment().setNote(second.simperiumKey) }
        waitForEditorText("Second note\nUntouched")

        assertSavedContent(first.simperiumKey, "First note\nOriginal edited")
        assertSavedContent(second.simperiumKey, "Second note\nUntouched")
    }

    @Test
    fun aRemoteChangeWhileEditingKeepsTheLocalTypingAndTheRemoteText() {
        val key = "durability-remote-" + System.nanoTime()
        val base = "Shared note\nBody"
        applyRemoteAdd(key, base)
        openEditor(key)

        typeAtEnd(" plus local typing")
        applyRemoteContentChange(key, base, "Remote heading\n$base", sourceVersion = 1)

        val merged = "Remote heading\nShared note\nBody plus local typing"
        waitForEditorText(merged)
        device.pressHome()
        assertSavedContent(key, merged)
    }

    private fun createLocalNote(content: String): Note {
        val note = notesBucket.newObject("durability-local-" + System.nanoTime())
        note.content = content
        note.save()
        createdKeys += note.simperiumKey
        return note
    }

    private fun openEditor(key: String) {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        scenario = ActivityScenario.launch(
            Intent(app, NoteEditorActivity::class.java).putExtra(NoteEditorFragment.ARG_ITEM_ID, key)
        )
        instrumentation.waitForIdleSync()
        SystemClock.sleep(SETTLE_MILLIS)
    }

    private fun editorFragment(): NoteEditorFragment {
        val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<NoteEditorActivity>()
            .single()
        return activity.supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()
    }

    private fun editor(): SimplenoteEditText =
        editorFragment().requireView().findViewById(R.id.note_content)

    private fun typeAtEnd(text: String) {
        instrumentation.runOnMainSync {
            val editor = editor()
            editor.requestFocus()
            editor.setSelection(editor.length())
        }
        // The keyboard can hold a key back while the next one overtakes it, so each waits for the one before.
        var expected = ""
        instrumentation.runOnMainSync { expected = editor().plainTextContent }
        text.forEach { character ->
            instrumentation.sendStringSync(character.toString())
            expected += character
            waitForTyped(expected)
        }
        instrumentation.waitForIdleSync()
    }

    private fun waitForTyped(expected: String) {
        val deadline = SystemClock.uptimeMillis() + TYPE_TIMEOUT_MILLIS
        var actual = ""
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync { actual = editor().plainTextContent }
            if (actual == expected) return
            SystemClock.sleep(TYPE_POLL_MILLIS)
        }
        fail("Typed text never arrived: expected [$expected] but the editor holds [$actual]")
    }

    private fun waitForEditorText(expected: String) {
        var actual: String? = null
        repeat(POLL_ATTEMPTS) {
            instrumentation.runOnMainSync { actual = editor().plainTextContent }
            if (actual == expected) return
            SystemClock.sleep(POLL_INTERVAL_MILLIS)
        }
        assertEquals(expected, actual)
    }

    private fun assertSavedContent(key: String, expected: String) {
        var actual: String? = null
        repeat(POLL_ATTEMPTS) {
            actual = notesBucket.get(key).content
            if (actual == expected) return
            SystemClock.sleep(POLL_INTERVAL_MILLIS)
        }
        assertEquals(expected, actual)
    }

    private fun applyRemoteAdd(key: String, content: String) {
        createdKeys += key
        val value = noteValue(content)
        notesBucket.applyRemoteChange(remoteChange(key, null, 1, patch(JSONObject(), value)))
        assertTrue(notesBucket.containsKey(key))
    }

    private fun applyRemoteContentChange(key: String, from: String, to: String, sourceVersion: Int) {
        val patch = patch(noteValue(from), noteValue(to))
        notesBucket.applyRemoteChange(remoteChange(key, sourceVersion, sourceVersion + 1, patch))
    }

    private fun remoteChange(key: String, sourceVersion: Int?, objectVersion: Int, patch: JSONObject) = RemoteChange(
        REMOTE_CLIENT_ID,
        key,
        JSONArray().put("$key-$objectVersion"),
        "cv-$key-$objectVersion",
        sourceVersion,
        objectVersion,
        RemoteChange.OPERATION_MODIFY,
        patch
    )

    private fun patch(from: JSONObject, to: JSONObject): JSONObject {
        val diff = JSONDiff.diff(from, to)
        return diff.optJSONObject(JSONDiff.DIFF_VALUE_KEY) ?: diff
    }

    private fun noteValue(content: String) = JSONObject()
        .put(Note.CONTENT_PROPERTY, content)
        .put(Note.TAGS_PROPERTY, JSONArray())
        .put(Note.SYSTEM_TAGS_PROPERTY, JSONArray())
        .put(Note.DELETED_PROPERTY, false)
        .put(Note.CREATION_DATE_PROPERTY, 1_700_000_000)
        .put(Note.MODIFICATION_DATE_PROPERTY, 1_700_000_000)
        .put(Note.SHARE_URL_PROPERTY, "")
        .put(Note.PUBLISH_URL_PROPERTY, "")
}
