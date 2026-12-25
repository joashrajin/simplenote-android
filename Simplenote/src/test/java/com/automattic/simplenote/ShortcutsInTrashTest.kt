package com.automattic.simplenote

import android.view.KeyEvent
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** The editor menu disables the checklist, history and share actions for a trashed note, and so do their shortcuts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShortcutsInTrashTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun theEditorIgnoresTheShortcutsOfDisabledActions() {
        app.open(CONTENT, isTrashed = true)

        assertShortcutsDoNothing()
    }

    @Test
    @Config(qualifiers = "large-land")
    fun thePaneBesideTheListIgnoresThemToo() {
        app.openTrashInTwoPanes(CONTENT)

        assertShortcutsDoNothing()
    }

    private fun assertShortcutsDoNothing() {
        // A second version, so that there is a history to show.
        app.changeElsewhere({ "$it more" })
        app.waitUntilReceived()
        app.settle()
        ShadowToast.reset()

        press(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        press(KeyEvent.KEYCODE_H, KeyEvent.META_CTRL_ON)
        press(KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON)
        app.idle()

        assertEquals("$CONTENT more", app.text())
        assertNull(app.screen.supportFragmentManager.findFragmentByTag(HistoryBottomSheetDialog.TAG))
        assertNull(app.screen.supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG))
        assertNull(ShadowToast.getTextOfLatestToast())
    }

    private fun press(keyCode: Int, meta: Int) {
        app.screen.onKeyUp(keyCode, KeyEvent(0L, 0L, KeyEvent.ACTION_UP, keyCode, 0, meta))
    }

    companion object {
        private const val CONTENT = "Trashed note"

        // Simperium's client loads a key store of a version that Robolectric's Bouncy Castle refuses by default.
        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }

        @JvmStatic
        @AfterClass
        fun resetTrustStore() {
            System.clearProperty("org.bouncycastle.bks.enable_v1")
        }
    }
}
