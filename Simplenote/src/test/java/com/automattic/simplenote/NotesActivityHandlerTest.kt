package com.automattic.simplenote

import android.os.Handler
import android.os.Looper
import android.view.MenuItem
import androidx.lifecycle.lifecycleScope
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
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
 * the main thread only after the animation delay. A refresh leaves the Empty Trash item as it is
 * until the trashed-note count arrives, so the icon does not blink grey on every list update.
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

    // The item is only touched once the deferred refresh has run and the count (0 here) has
    // come back; an empty trash then disables it.
    @Test
    fun updateTrashMenuItemDefersRefreshToMainLooper() {
        val activity = Robolectric.buildActivity(NotesActivity::class.java).create().get()
        val emptyTrashMenuItem = setEmptyTrashMenuItem(activity)
        useTrashedNoteCount(activity, CompletableDeferred(0))

        val mainLooper = shadowOf(Looper.getMainLooper())

        activity.updateTrashMenuItem(true)

        assertFalse("The deferred refresh must be pending on the main looper", mainLooper.isIdle)
        mainLooper.idle()
        verify(emptyTrashMenuItem, never()).setEnabled(any())

        mainLooper.idleFor(1, TimeUnit.SECONDS)

        verify(emptyTrashMenuItem, atLeastOnce()).setIcon(R.drawable.ic_trash_disabled_24dp)
        verify(emptyTrashMenuItem, atLeastOnce()).setEnabled(false)
    }

    @Test
    fun updateTrashMenuItemKeepsTheShownStateUntilTheCountArrives() {
        val activity = Robolectric.buildActivity(NotesActivity::class.java).create().get()
        val emptyTrashMenuItem = setEmptyTrashMenuItem(activity)
        val trashedCount = CompletableDeferred<Int>()
        useTrashedNoteCount(activity, trashedCount)

        activity.updateTrashMenuItem()
        shadowOf(Looper.getMainLooper()).idle()

        verify(emptyTrashMenuItem, never()).setIcon(R.drawable.ic_trash_disabled_24dp)
        verify(emptyTrashMenuItem, never()).setEnabled(false)

        trashedCount.complete(3)
        shadowOf(Looper.getMainLooper()).idle()

        verify(emptyTrashMenuItem, atLeastOnce()).setIcon(R.drawable.av_trash_empty_24dp)
        verify(emptyTrashMenuItem, atLeastOnce()).setEnabled(true)
        verify(emptyTrashMenuItem, never()).setEnabled(false)
    }

    private fun setEmptyTrashMenuItem(activity: NotesActivity): MenuItem {
        val emptyTrashMenuItem = mock<MenuItem>()
        val field = NotesActivity::class.java.getDeclaredField("mEmptyTrashMenuItem")
        field.isAccessible = true
        field.set(activity, emptyTrashMenuItem)
        return emptyTrashMenuItem
    }

    private fun useTrashedNoteCount(activity: NotesActivity, count: CompletableDeferred<Int>) {
        val repository = TrashedCountNotesRepository(count)
        NotesActivity::class.java.getDeclaredField("mNotesActivityStreams")
            .apply { isAccessible = true }
            .set(activity, NotesActivityStreams(repository, activity.lifecycleScope))
    }

    private class TrashedCountNotesRepository(
        private val count: CompletableDeferred<Int>
    ) : NotesRepository by ScreenshotNotesRepository() {
        override suspend fun trashedNoteCount(): Int = count.await()
    }
}
