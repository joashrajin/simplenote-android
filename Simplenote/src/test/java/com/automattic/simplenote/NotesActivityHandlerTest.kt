package com.automattic.simplenote

import android.os.Handler
import android.os.Looper
import android.view.MenuItem
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Characterization of NotesActivity's options-menu refresh handlers: the debounce handler field
 * must stay bound to the main looper, and the trash-menu refresh posted through it must run on
 * the main thread only after the animation delay.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityHandlerTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun invalidateOptionsMenuHandlerIsBoundToMainLooper() {
        val activity = Robolectric.buildActivity(NotesActivity::class.java).create().get()

        val field = NotesActivity::class.java.getDeclaredField("mInvalidateOptionsMenuHandler")
        field.isAccessible = true
        val handler = field.get(activity) as Handler

        assertSame(Looper.getMainLooper(), handler.looper)
    }

    @Test
    fun updateTrashMenuItemDefersRefreshToMainLooper() {
        val activity = Robolectric.buildActivity(NotesActivity::class.java).create().get()
        val emptyTrashMenuItem = mock<MenuItem>()
        val field = NotesActivity::class.java.getDeclaredField("mEmptyTrashMenuItem")
        field.isAccessible = true
        field.set(activity, emptyTrashMenuItem)

        val mainLooper = shadowOf(Looper.getMainLooper())

        activity.updateTrashMenuItem(true)

        assertFalse("The deferred refresh must be pending on the main looper", mainLooper.isIdle)
        mainLooper.idle()
        verify(emptyTrashMenuItem, never()).setEnabled(any())

        mainLooper.idleFor(1, TimeUnit.SECONDS)

        verify(emptyTrashMenuItem, atLeastOnce()).setIcon(R.drawable.ic_trash_disabled_24dp)
        verify(emptyTrashMenuItem, atLeastOnce()).setEnabled(false)
    }
}