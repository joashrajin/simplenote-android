package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.widget.EditText
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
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
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/** A note pasted to more than a cursor window holds is still there when its editor comes back, not deleted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteEditorActivityLongNoteTest {
    private lateinit var application: Simplenote
    private lateinit var editor: ActivityController<NoteEditorActivity>

    @Before
    fun openTheNote() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        val note: Note = application.mBuckets.notes.newObject(KEY)
        note.content = "Title\nshort"
        note.save()
        waitUntil("the note is stored") { storedLength() > 0 }
        editor = Robolectric.buildActivity(
            NoteEditorActivity::class.java,
            Intent(application, NoteEditorActivity::class.java).putExtra(NoteEditorFragment.ARG_ITEM_ID, KEY),
        )
        editor.setup()
        waitUntil("the note opens") { openNote() != null }
    }

    @After
    fun close() {
        runCatching { editor.pause().stop().destroy() }
    }

    @Test
    fun aLongPasteStaysOneNoteInAnOpenEditor() {
        text().append("\n" + "word ".repeat(600_000))
        idle(200)
        editor.pause().stop()
        waitUntil("the paste is stored") { storedLength() > 2_500_000 }

        comeBack()

        assertStillOpen()
    }

    private fun comeBack() {
        editor.restart().start().resume().visible()
        // The stored note is read off the main thread.
        repeat(100) {
            idle(50)
            Thread.sleep(10)
        }
    }

    private fun assertStillOpen() {
        assertFalse(editor.get().isFinishing)
        assertEquals(null, ShadowToast.getTextOfLatestToast())
        assertEquals(1, application.mBuckets.notes.count())
    }

    private fun pane(): NoteEditorFragment? {
        val fragments = editor.get().supportFragmentManager.fragments
        return (fragments + fragments.flatMap { it.childFragmentManager.fragments })
            .filterIsInstance<NoteEditorFragment>().firstOrNull()
    }

    private fun openNote(): Note? = pane()?.let { ReflectionHelpers.getField<Note?>(it, "mNote") }

    private fun text(): EditText = pane()!!.requireView().findViewById(R.id.note_content)

    private fun storedLength(): Int = application.openOrCreateDatabase("simperium-store", 0, null).use { database ->
        database.rawQuery("SELECT length(data) FROM objects WHERE key = ?", arrayOf(KEY)).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    private fun idle(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!condition()) {
            assertTrue("Timed out waiting until $what", System.currentTimeMillis() < deadline)
            idle(50)
            Thread.sleep(10)
        }
    }

    companion object {
        private const val KEY = "long-note"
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
