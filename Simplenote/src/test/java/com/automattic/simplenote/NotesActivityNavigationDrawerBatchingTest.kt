package com.automattic.simplenote

import android.annotation.SuppressLint
import android.content.Context
import android.os.Parcelable
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.view.menu.MenuItemImpl
import androidx.appcompat.view.menu.MenuPresenter
import androidx.appcompat.view.menu.MenuView
import androidx.appcompat.view.menu.SubMenuBuilder
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.google.android.material.navigation.NavigationView
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
import java.util.concurrent.Executor

@SuppressLint("RestrictedApi")
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityNavigationDrawerBatchingTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var controller: ActivityController<NotesActivity>
    private lateinit var activity: NotesActivity
    private lateinit var navigationView: NavigationView
    private lateinit var menuBuilder: MenuBuilder
    private lateinit var presenterCounter: CountingMenuPresenter

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ScreenshotDataOverrides.notesRepository = ScreenshotNotesRepository()
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        ScreenshotHarness.settle()
        activity = controller.get()
        navigationView = activity.findViewById(R.id.navigation_view)
        menuBuilder = navigationView.menu as MenuBuilder
        presenterCounter = CountingMenuPresenter()
        menuBuilder.addMenuPresenter(presenterCounter)
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        controller.destroy()
        ScreenshotDataOverrides.notesRepository = null
    }

    @Test
    fun rebuilding500CustomTagsDispatchesSinglePresenterUpdate() {
        val tags = (1..500).map { i -> tag("tag-%04d".format(i)) }
        presenterCounter.reset()

        activity.onNavigationTags(tags, isInitial = true)

        assertEquals(1, presenterCounter.updateCount)
        assertNotNull(menuBuilder.findItem(TagsAdapter.TAGS_ID))
        assertNotNull(menuBuilder.findItem(TagsAdapter.UNTAGGED_NOTES_ID))
        assertEquals(500, customTagTitles().size)
        assertTrue(menuBuilder.findItem(TagsAdapter.ALL_NOTES_ID).isChecked)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.empty_tags_hint_divider).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.empty_tags_hint_text).visibility)
    }

    @Test
    fun unchangedResumeSkipsMenuRebuildAndPreservesSelectionAndTitle() {
        activity.onNavigationTags(listOf(tag("work"), tag("zoo")), isInitial = true)
        ScreenshotHarness.settle()

        val workId = (0 until menuBuilder.size())
            .map(menuBuilder::getItem)
            .first { it.title == "work" }
            .itemId
        assertTrue(menuBuilder.performIdentifierAction(workId, 0))
        ScreenshotHarness.settle()

        val tagsHeaderBefore = menuBuilder.findItem(TagsAdapter.TAGS_ID)
        val workItemBefore = menuBuilder.findItem(workId)
        val untaggedBefore = menuBuilder.findItem(TagsAdapter.UNTAGGED_NOTES_ID)
        presenterCounter.reset()

        // Fresh Tag instances with identical (simperiumKey, name) order simulate an unchanged resume.
        activity.onNavigationTags(listOf(tag("work"), tag("zoo")), isInitial = true)
        ScreenshotHarness.settle()

        assertEquals(0, presenterCounter.updateCount)
        assertSame(tagsHeaderBefore, menuBuilder.findItem(TagsAdapter.TAGS_ID))
        assertSame(workItemBefore, menuBuilder.findItem(workId))
        assertSame(untaggedBefore, menuBuilder.findItem(TagsAdapter.UNTAGGED_NOTES_ID))
        assertTrue(menuBuilder.findItem(workId).isChecked)
        assertEquals("work", activity.supportActionBar!!.title.toString())
    }

    @Test
    fun emptyInitialRenderAndAllInvalidationTransitionsUpdateDrawerState() {
        // Fresh empty state renders Tags header, Edit listener, and empty hint.
        activity.onNavigationTags(emptyList(), isInitial = true)
        assertNotNull(menuBuilder.findItem(TagsAdapter.TAGS_ID))
        assertNull(menuBuilder.findItem(TagsAdapter.UNTAGGED_NOTES_ID))
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.empty_tags_hint_divider).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.empty_tags_hint_text).visibility)
        assertEditButtonLaunchesTagsActivity()

        // Unchanged empty resume skips rebuild.
        presenterCounter.reset()
        activity.onNavigationTags(emptyList(), isInitial = true)
        assertEquals(0, presenterCounter.updateCount)

        // Adding the first tag invalidates snapshot and hides empty hint.
        presenterCounter.reset()
        activity.onNavigationTags(listOf(tag("alpha")), isInitial = false)
        assertEquals(1, presenterCounter.updateCount)
        assertEquals(listOf("alpha"), customTagTitles())
        assertNotNull(menuBuilder.findItem(TagsAdapter.UNTAGGED_NOTES_ID))
        assertEquals(View.GONE, activity.findViewById<View>(R.id.empty_tags_hint_divider).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.empty_tags_hint_text).visibility)
        assertEditButtonLaunchesTagsActivity()

        // Case-only rename with the same simperiumKey invalidates snapshot.
        presenterCounter.reset()
        val renamed = Tag(TagUtils.hashTag("alpha")).apply { name = "Alpha" }
        activity.onNavigationTags(listOf(renamed), isInitial = false)
        assertEquals(1, presenterCounter.updateCount)
        assertEquals(listOf("Alpha"), customTagTitles())

        // Changing tag sort order invalidates snapshot.
        activity.onNavigationTags(listOf(tag("alpha"), tag("beta")), isInitial = false)
        presenterCounter.reset()
        activity.onNavigationTags(listOf(tag("beta"), tag("alpha")), isInitial = true)
        assertEquals(1, presenterCounter.updateCount)
        assertEquals(listOf("beta", "alpha"), customTagTitles())

        // Deleting the last tag invalidates snapshot and restores empty hint + Edit listener.
        presenterCounter.reset()
        activity.onNavigationTags(emptyList(), isInitial = false)
        assertEquals(1, presenterCounter.updateCount)
        assertEquals(emptyList<String>(), customTagTitles())
        assertNull(menuBuilder.findItem(TagsAdapter.UNTAGGED_NOTES_ID))
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.empty_tags_hint_divider).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.empty_tags_hint_text).visibility)
        assertEditButtonLaunchesTagsActivity()
    }

    @Test
    fun benchmark500TagsBatchedAndUnchangedResumeVsUnbatched() {
        val tags500 = (1..500).map { i -> tag("tag-%04d".format(i)) }
        val tags500Copy = (1..500).map { i -> tag("tag-%04d".format(i)) }

        // Warmup both code paths to reduce one-time JIT and inflation noise.
        rebuildUnbatched(tags500)
        activity.onNavigationTags(tags500, isInitial = true)

        // Reset snapshot so the timed batched run performs a full 500-tag rebuild.
        activity.onNavigationTags(emptyList(), isInitial = false)

        // 1. Measure unbatched 500-tag rebuild (legacy behavior).
        presenterCounter.reset()
        val unbatchedStart = System.nanoTime()
        rebuildUnbatched(tags500)
        val unbatchedNanos = System.nanoTime() - unbatchedStart
        val unbatchedUpdates = presenterCounter.updateCount

        // 2. Measure batched 500-tag rebuild via NotesActivity.onNavigationTags.
        presenterCounter.reset()
        val batchedStart = System.nanoTime()
        activity.onNavigationTags(tags500, isInitial = true)
        val batchedNanos = System.nanoTime() - batchedStart
        val batchedUpdates = presenterCounter.updateCount

        // 3. Measure unchanged resume via NotesActivity.onNavigationTags.
        presenterCounter.reset()
        val resumeStart = System.nanoTime()
        activity.onNavigationTags(tags500Copy, isInitial = true)
        val resumeNanos = System.nanoTime() - resumeStart
        val resumeUpdates = presenterCounter.updateCount

        println(
            "Drawer 500-tag benchmark: " +
                "unbatched=${unbatchedNanos / 1_000_000.0}ms ($unbatchedUpdates presenter updates), " +
                "batched=${batchedNanos / 1_000_000.0}ms ($batchedUpdates presenter update), " +
                "unchangedResume=${resumeNanos / 1_000_000.0}ms ($resumeUpdates presenter updates)"
        )

        assertTrue("Expected unbatched updates > 1000, was $unbatchedUpdates", unbatchedUpdates > 1000)
        assertEquals(1, batchedUpdates)
        assertEquals(0, resumeUpdates)
        assertTrue(
            "Expected batched ($batchedNanos ns) < unbatched ($unbatchedNanos ns)",
            batchedNanos < unbatchedNanos
        )
        assertTrue(
            "Expected unchanged resume ($resumeNanos ns) < unbatched ($unbatchedNanos ns)",
            resumeNanos < unbatchedNanos
        )
    }

    private fun rebuildUnbatched(tags: List<Tag>) {
        menuBuilder.removeGroup(1)
        menuBuilder.removeGroup(2)
        menuBuilder.add(1, TagsAdapter.TAGS_ID, Menu.NONE, activity.getString(R.string.tags))
            .setActionView(R.layout.drawer_action_edit)
            .setEnabled(false)
        tags.forEachIndexed { index, tag ->
            menuBuilder.add(1, index + 2, Menu.NONE, tag.name).setCheckable(true)
        }
        menuBuilder.add(2, TagsAdapter.UNTAGGED_NOTES_ID, Menu.NONE, activity.getString(R.string.untagged_notes))
            .setIcon(R.drawable.ic_untagged_24dp)
            .setCheckable(true)
        menuBuilder.findItem(TagsAdapter.ALL_NOTES_ID).isChecked = true
    }

    private fun assertEditButtonLaunchesTagsActivity() {
        val tagsHeader = menuBuilder.findItem(TagsAdapter.TAGS_ID)
        tagsHeader.actionView!!.findViewById<View>(R.id.edit).performClick()
        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(TagsActivity::class.java.name, startedIntent.component?.className)
    }

    private fun customTagTitles(): List<String> = (0 until menuBuilder.size())
        .map(menuBuilder::getItem)
        .filter { it.itemId >= 0 }
        .map { it.title.toString() }

    private fun tag(name: String) = Tag(TagUtils.hashTag(name)).apply {
        this.name = name
    }

    private class CountingMenuPresenter : MenuPresenter {
        var updateCount = 0
            private set

        fun reset() {
            updateCount = 0
        }

        override fun initForMenu(context: Context, menu: MenuBuilder) = Unit
        override fun getMenuView(root: ViewGroup?): MenuView? = null
        override fun updateMenuView(cleared: Boolean) {
            updateCount++
        }

        override fun setCallback(cb: MenuPresenter.Callback?) = Unit
        override fun onSubMenuSelected(subMenu: SubMenuBuilder?): Boolean = false
        override fun onCloseMenu(menu: MenuBuilder?, allMenusAreClosing: Boolean) = Unit
        override fun flagActionItems(): Boolean = false
        override fun expandItemActionView(menu: MenuBuilder?, item: MenuItemImpl?): Boolean = false
        override fun collapseItemActionView(menu: MenuBuilder?, item: MenuItemImpl?): Boolean = false
        override fun getId(): Int = 0
        override fun onSaveInstanceState(): Parcelable? = null
        override fun onRestoreInstanceState(state: Parcelable?) = Unit
    }
}
