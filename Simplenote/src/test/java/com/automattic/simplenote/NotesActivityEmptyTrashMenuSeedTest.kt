package com.automattic.simplenote

import android.content.Context
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.view.menu.MenuBuilder
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.google.android.material.navigation.NavigationView
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.Executor
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * Pins how onCreateOptionsMenu seeds the Empty Trash item before the async trashed-note count
 * arrives: disabled while no count is known, and from the last known count once one is, so a
 * menu rebuilt by invalidateOptionsMenu does not blink the icon grey.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityEmptyTrashMenuSeedTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private var controller: ActivityController<NotesActivity>? = null
    private val repository = HeldTrashedCountNotesRepository()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        controller?.destroy()
    }

    @Test
    fun emptyTrashItemIsDisabledBeforeTheFirstCountArrives() {
        val activity = launchInTrash()

        val emptyTrashItem = emptyTrashItem(buildOptionsMenu(activity))
        idleMainLooper()

        assertTrue(emptyTrashItem.isVisible)
        assertFalse(emptyTrashItem.isEnabled)
    }

    @Test
    fun rebuiltMenuIsEnabledFromTheLastCountBeforeTheNewCountArrives() {
        val activity = launchInTrash()
        val firstMenuItem = emptyTrashItem(buildOptionsMenu(activity))
        repository.pending.complete(3)
        idleMainLooper()
        assertTrue(firstMenuItem.isEnabled)

        repository.pending = CompletableDeferred()
        val rebuiltMenuItem = emptyTrashItem(buildOptionsMenu(activity))
        idleMainLooper()

        assertTrue(rebuiltMenuItem.isEnabled)
    }

    private fun launchInTrash(): NotesActivity {
        val controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        this.controller = controller
        ScreenshotHarness.settle()
        val activity = controller.get()
        NotesActivity::class.java.getDeclaredField("mNotesActivityStreams")
            .apply { isAccessible = true }
            .set(activity, NotesActivityStreams(repository, activity.lifecycleScope))
        activity.findViewById<NavigationView>(R.id.navigation_view).menu
            .performIdentifierAction(TagsAdapter.TRASH_ID, 0)
        ScreenshotHarness.settle()
        return activity
    }

    private fun buildOptionsMenu(activity: NotesActivity): Menu {
        val menu = MenuBuilder(activity)
        activity.onCreateOptionsMenu(menu)
        return menu
    }

    private fun emptyTrashItem(menu: Menu): MenuItem = menu.findItem(R.id.menu_empty_trash)

    private fun idleMainLooper() = shadowOf(Looper.getMainLooper()).idle()

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    // Each count request awaits the deferred current at call time, so a test can hold it back.
    private class HeldTrashedCountNotesRepository : NotesRepository by ScreenshotNotesRepository() {
        var pending = CompletableDeferred<Int>()

        override suspend fun trashedNoteCount(): Int = pending.await()
    }
}
