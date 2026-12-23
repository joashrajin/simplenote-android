package com.automattic.simplenote

import android.content.Context
import android.content.DialogInterface
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.widget.SearchView
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.navigation.NavigationView
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

/**
 * Characterization tests pinning NotesActivity behavior no existing unit test covers: search
 * expand/submit/collapse; trash drawer selection and the empty-trash confirmation dialog; and
 * navigation drawer tag selection. The preferences, note-editor, and login results are pinned in
 * [NotesActivityResultTest]. The activity launches on top of the screenshot test doubles
 * (in-memory repositories, mocked Simperium buckets/user) so no network or bucket I/O occurs.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityCharacterizationTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val activityControllers = mutableListOf<ActivityController<NotesActivity>>()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        // Skip the first-launch welcome flow: it would set PREF_ACCOUNT_REQUIRED and onResume
        // would bounce to the login activity.
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
        activityControllers.asReversed().forEach { it.destroy() }
        activityControllers.clear()
    }

    @Test
    fun searchExpandLocksDrawerAndShowsSearchEmptyState() {
        val activity = launchActivity()
        val menu = buildOptionsMenu(activity)
        val searchItem = menu.findItem(R.id.menu_search)

        searchItem.expandActionView()
        ScreenshotHarness.settle()

        assertEquals(
            DrawerLayout.LOCK_MODE_LOCKED_CLOSED,
            drawerLayout(activity).getDrawerLockMode(GravityCompat.START)
        )
        assertEquals(View.GONE, fab(activity).visibility)
        assertEquals(appContext().getString(R.string.empty_notes_search), emptyText(activity))
        assertEquals(
            appContext().getString(R.string.empty_notes_search_button_default),
            emptyButtonText(activity)
        )
    }

    @Test
    fun searchQuerySubmitUpdatesSearchState() {
        val activity = launchActivity()
        val menu = buildOptionsMenu(activity)
        val searchItem = menu.findItem(R.id.menu_search)
        searchItem.expandActionView()
        val searchView = searchItem.actionView as SearchView

        searchView.setQuery("groceries", true)
        ScreenshotHarness.settle()

        val viewModel = viewModelOf(activity)
        assertTrue(viewModel.isSearching)
        assertEquals("groceries", viewModel.searchString)
        assertEquals(appContext().getString(R.string.empty_notes_search), emptyText(activity))
        assertEquals(
            appContext().getString(R.string.empty_notes_search_button, "groceries"),
            emptyButtonText(activity)
        )
    }

    @Test
    fun searchCollapseRestoresListState() {
        val activity = launchActivity()
        val menu = buildOptionsMenu(activity)
        val searchItem = menu.findItem(R.id.menu_search)
        searchItem.expandActionView()
        (searchItem.actionView as SearchView).setQuery("groceries", true)
        ScreenshotHarness.settle()

        searchItem.collapseActionView()
        ScreenshotHarness.settle()

        val viewModel = viewModelOf(activity)
        assertEquals(
            DrawerLayout.LOCK_MODE_UNLOCKED,
            drawerLayout(activity).getDrawerLockMode(GravityCompat.START)
        )
        assertEquals(View.VISIBLE, fab(activity).visibility)
        assertFalse(viewModel.isSearching)
        assertNull(viewModel.searchString)
        assertEquals(appContext().getString(R.string.empty_notes_all), emptyText(activity))
    }

    @Test
    fun drawerSelectsCustomTag() {
        val activity = launchActivity()
        val navMenu = navigationView(activity).menu
        val recipesItem = navMenu.findItem(CUSTOM_TAG_RECIPES_ID)
        assertNotNull(recipesItem)
        assertEquals("Recipes", recipesItem?.title?.toString())

        navMenu.performIdentifierAction(CUSTOM_TAG_RECIPES_ID, 0)
        ScreenshotHarness.settle()

        assertEquals("Recipes", activity.supportActionBar?.title?.toString())
        assertTrue(activity.getNoteListFragment().isLongClickable())
        assertEquals(
            appContext().getString(R.string.empty_notes_tag, "Recipes"),
            emptyText(activity)
        )
    }

    @Test
    fun drawerKeepsTheTagsHeaderAndItsEditButtonWithNoTags() {
        val activity = launchActivity()

        ReflectionHelpers.callInstanceMethod<Any>(
            activity,
            "updateNavigationDrawerItems",
            ReflectionHelpers.ClassParameter.from(List::class.java, emptyList<Tag>()),
        )
        val menu = navigationView(activity).menu
        val header = (0 until menu.size()).map { menu.getItem(it) }
            .single { it.title == appContext().getString(R.string.tags) }
        header.actionView!!.findViewById<View>(R.id.edit).performClick()

        assertEquals(
            TagsActivity::class.java.name,
            shadowOf(activity).nextStartedActivity.component?.className
        )
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.empty_tags_hint_text).visibility)
    }

    @Test
    fun drawerSelectsTrash() {
        val activity = launchActivity()
        val navMenu = navigationView(activity).menu

        navMenu.performIdentifierAction(TagsAdapter.TRASH_ID, 0)
        ScreenshotHarness.settle()

        assertEquals(appContext().getString(R.string.trash), activity.supportActionBar?.title?.toString())
        assertTrue(activity.getNoteListFragment().isLongClickable())
        assertEquals(appContext().getString(R.string.empty_notes_trash), emptyText(activity))
        val fab = activity.findViewById<View>(R.id.fab_button)
        val list = activity.findViewById<View>(android.R.id.list)
        assertNotNull(fab)
        assertFalse(fab.isShown)
        assertEquals(0, list?.paddingBottom)
    }

    @Test
    fun trashKeepsNewNoteFabHiddenWhenSearchCollapses() {
        val activity = launchActivity()
        navigationView(activity).menu.performIdentifierAction(TagsAdapter.TRASH_ID, 0)
        ScreenshotHarness.settle()

        val menu = buildOptionsMenu(activity)
        val searchItem = menu.findItem(R.id.menu_search)
        searchItem.expandActionView()
        ScreenshotHarness.settle()
        searchItem.collapseActionView()
        ScreenshotHarness.settle()

        val fab = activity.findViewById<View>(R.id.fab_button)
        val list = activity.findViewById<View>(android.R.id.list)
        assertNotNull(fab)
        assertFalse(fab.isShown)
        assertEquals(0, list?.paddingBottom)

        // Switching back to All Notes restores the FAB and bottom padding.
        navigationView(activity).menu.performIdentifierAction(TagsAdapter.ALL_NOTES_ID, 0)
        ScreenshotHarness.settle()
        assertTrue(fab.isShown)
        assertTrue((list?.paddingBottom ?: 0) > 0)
    }

    @Test
    fun drawerSettingsLaunchesPreferencesActivity() {
        val activity = launchActivity()
        val settingsItem = navigationView(activity).menu.findItem(TagsAdapter.SETTINGS_ID)
        assertNotNull(settingsItem)

        // NavigationView routes selection through its own package-private listener field. Driving
        // that listener plus the drawer toggle directly keeps the assertion independent of the
        // drawer close animation, which Robolectric does not run to completion.
        val listener = navigationView(activity).field<NavigationView.OnNavigationItemSelectedListener>(
            NavigationView::class.java, "listener"
        )
        assertFalse(listener.onNavigationItemSelected(settingsItem))

        val toggle = activity.field<ActionBarDrawerToggle>(NotesActivity::class.java, "mDrawerToggle")
        toggle.onDrawerClosed(navigationView(activity))

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(PreferencesActivity::class.java.name, started?.component?.className)
    }

    @Test
    fun emptyTrashDialogCancelKeepsItemDisabled() {
        val activity = launchActivity()
        navigationView(activity).menu.performIdentifierAction(TagsAdapter.TRASH_ID, 0)
        ScreenshotHarness.settle()
        val emptyTrashItem = buildOptionsMenu(activity).findItem(R.id.menu_empty_trash)
        assertTrue(emptyTrashItem.isVisible)

        activity.onOptionsItemSelected(emptyTrashItem)
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        val alertDialog = dialog as AlertDialog
        assertTrue(
            textsIn(alertDialog.window?.decorView)
                .contains(appContext().getString(R.string.confirm_empty_trash))
        )

        alertDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        ScreenshotHarness.settle()

        assertFalse(alertDialog.isShowing)
        assertFalse(emptyTrashItem.isEnabled)
    }

    @Test
    fun emptyTrashDialogConfirmDismissesDialog() {
        val activity = launchActivity()
        navigationView(activity).menu.performIdentifierAction(TagsAdapter.TRASH_ID, 0)
        ScreenshotHarness.settle()
        val emptyTrashItem = buildOptionsMenu(activity).findItem(R.id.menu_empty_trash)

        activity.onOptionsItemSelected(emptyTrashItem)
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        val alertDialog = dialog as AlertDialog

        alertDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        ScreenshotHarness.settle()

        assertFalse(alertDialog.isShowing)
        assertFalse(emptyTrashItem.isEnabled)
    }

    private fun launchActivity(): NotesActivity {
        val controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        activityControllers += controller
        ScreenshotHarness.settle()
        return controller.get()
    }

    private fun buildOptionsMenu(activity: NotesActivity): Menu {
        val menu = MenuBuilder(activity)
        activity.onCreateOptionsMenu(menu)
        return menu
    }

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun drawerLayout(activity: NotesActivity): DrawerLayout =
        activity.findViewById(R.id.drawer_layout)

    private fun navigationView(activity: NotesActivity): NavigationView =
        activity.findViewById(R.id.navigation_view)

    private fun fab(activity: NotesActivity): FloatingActionButton =
        activity.getNoteListFragment().requireView().findViewById(R.id.fab_button)

    private fun emptyView(activity: NotesActivity): View =
        activity.getNoteListFragment().requireView().findViewById(android.R.id.empty)

    private fun emptyText(activity: NotesActivity): String =
        emptyView(activity).findViewById<TextView>(R.id.text).text.toString()

    private fun emptyButtonText(activity: NotesActivity): String =
        emptyView(activity).findViewById<TextView>(R.id.button).text.toString()

    @Suppress("UNCHECKED_CAST")
    private fun <T> Any.field(owner: Class<*>, name: String): T {
        val field = owner.getDeclaredField(name).apply { isAccessible = true }
        return field.get(this) as T
    }

    private fun viewModelOf(activity: NotesActivity): NoteListViewModel =
        activity.getNoteListFragment()
            .field<NoteListViewModel>(NoteListFragment::class.java, "mViewModel")

    private fun textsIn(root: View?): List<String> {
        val texts = mutableListOf<String>()
        fun walk(view: View) {
            if (view is TextView) view.text?.toString()?.let { texts += it }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
        }
        root?.let { walk(it) }
        return texts
    }

    companion object {
        // Sample tags are served alphabetically (Recipes, Travel, Work) and custom tags get the
        // adapter position as their menu id (mMinimumItemsPrimary == 2).
        private const val CUSTOM_TAG_RECIPES_ID = 2
    }
}