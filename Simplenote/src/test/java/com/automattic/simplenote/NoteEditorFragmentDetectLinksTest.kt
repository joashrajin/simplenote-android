package com.automattic.simplenote

import android.content.Intent
import android.content.SharedPreferences
import android.os.Looper
import android.text.style.URLSpan
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.widgets.SimplenoteEditText
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Detect links switch is on by default in Settings, but its value is only stored once Settings has been opened.
 * The editor has to treat a missing value the way the switch does, and keep to a stored one. The production
 * Simplenote application runs, because the editor loads its note from the application's notes bucket. Robolectric's
 * Bouncy Castle refuses version 1 BKS key stores unless told otherwise, and the Simperium client loads one for its
 * pinned certificates when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorFragmentDetectLinksTest {
    private lateinit var application: Simplenote
    private lateinit var preferences: SharedPreferences
    private var controller: ActivityController<NoteEditorActivity>? = null

    @Before
    fun storeNote() {
        application = ApplicationProvider.getApplicationContext()
        preferences = PreferenceManager.getDefaultSharedPreferences(application)
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = CONTENT
        note.save()
    }

    @After
    fun closeEditor() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        controller = null
    }

    @Test
    fun aFreshInstallDetectsLinksWithoutOpeningSettings() {
        assertFalse(preferences.contains(PrefUtils.PREF_DETECT_LINKS))

        openNote()

        waitUntil { links().isNotEmpty() }
        assertEquals(listOf(LINK), links())
        assertFalse(preferences.contains(PrefUtils.PREF_DETECT_LINKS))
    }

    @Test
    fun aStoredFalseKeepsLinkDetectionOff() {
        preferences.edit(commit = true) { putBoolean(PrefUtils.PREF_DETECT_LINKS, false) }

        openNote()
        // Links are found in the background, so a search started by mistake needs time to show.
        repeat(25) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }

        assertEquals(emptyList<String>(), links())
        assertFalse(preferences.getBoolean(PrefUtils.PREF_DETECT_LINKS, true))
    }

    @Test
    fun aStoredTrueKeepsLinkDetectionOn() {
        preferences.edit(commit = true) { putBoolean(PrefUtils.PREF_DETECT_LINKS, true) }

        openNote()

        waitUntil { links().isNotEmpty() }
        assertEquals(listOf(LINK), links())
        assertTrue(preferences.getBoolean(PrefUtils.PREF_DETECT_LINKS, false))
    }

    private fun openNote() {
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        waitUntil { editor()?.text?.toString() == CONTENT }
        assertEquals(CONTENT, editor()?.text?.toString())
    }

    // Gives up after ten seconds and leaves the failure to the assertion that follows.
    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun editor(): SimplenoteEditText? = controller?.get()?.findViewById(R.id.note_content)

    private fun links(): List<String> {
        val text = editor()!!.text!!
        return text.getSpans(0, text.length, URLSpan::class.java).map { it.url }
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "detect-links-note"
        private const val LINK = "https://simplenote.com/help"
        private const val CONTENT = "Reading list\nStart with $LINK today"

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
