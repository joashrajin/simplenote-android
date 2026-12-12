package com.automattic.simplenote

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Looper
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
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.TagsAdapter
import com.automattic.simplenote.viewmodels.NoteListViewModel
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.navigation.NavigationView
import com.simperium.Simperium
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

/**
 * Characterization tests pinning NotesActivity behavior no existing unit test covers:
 * onActivityResult handling for the preferences, note-editor, and login results; search
 * expand/submit/collapse; trash drawer selection and the empty-trash confirmation dialog; and
 * navigation drawer tag selection. The activity launches on top of the screenshot test doubles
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
    fun onActivityResultPreferencesRefreshesTheNoteList() {
        val activity = launchActivity()
        val viewModel = viewModelOf(activity)
        val sequenceBefore = refreshSequenceOf(viewModel)

        activity.onActivityResult(Simplenote.INTENT_PREFERENCES, Activity.RESULT_OK, null)

        assertEquals(sequenceBefore + 1, refreshSequenceOf(viewModel))
        ScreenshotHarness.settle()
        assertNotNull(viewModel.noteList.value)
        assertEquals(View.VISIBLE, emptyView(activity).visibility)
        assertEquals(appContext().getString(R.string.empty_notes_all), emptyText(activity))
    }

    @Test
    fun onActivityResultEditNoteWithDeletedNoteShowsUndoBar() {
        val activity = launchActivity()
        val data = Intent().putExtra(Simplenote.DELETED_NOTE_ID, "note-1")

        activity.onActivityResult(Simplenote.INTENT_EDIT_NOTE, Activity.RESULT_OK, data)
        shadowOf(Looper.getMainLooper()).idle()

        val snackbarText = findTextViewWithId(
            activity.window.decorView,
            com.google.android.material.R.id.snackbar_text
        )
        assertNotNull(snackbarText)
        assertEquals(appContext().getString(R.string.note_deleted), snackbarText?.text?.toString())
    }

    @Test
    fun onActivityResultEditNoteCanceledShowsNoUndoBar() {
        val activity = launchActivity()
        val data = Intent().putExtra(Simplenote.DELETED_NOTE_ID, "note-1")

        activity.onActivityResult(Simplenote.INTENT_EDIT_NOTE, Activity.RESULT_CANCELED, data)
        activity.onActivityResult(Simplenote.INTENT_EDIT_NOTE, Activity.RESULT_OK, Intent())
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(
            findTextViewWithId(
                activity.window.decorView,
                com.google.android.material.R.id.snackbar_text
            )
        )
    }

    @Test
    fun onActivityResultSignupCancelFinishesWhenAccountRequired() {
        val activity = launchActivity()
        setAccountRequired(true)

        activity.onActivityResult(Simperium.SIGNUP_SIGNIN_REQUEST, Activity.RESULT_CANCELED, null)
        ScreenshotHarness.settle()

        assertTrue(activity.isFinishing)
    }

    @Test
    fun onActivityResultSignupCancelDoesNotFinishWhenAccountNotRequired() {
        val activity = launchActivity()

        activity.onActivityResult(Simperium.SIGNUP_SIGNIN_REQUEST, Activity.RESULT_CANCELED, null)
        ScreenshotHarness.settle()

        assertFalse(activity.isFinishing)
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
            appContext().getString(R.string.empty_notes_search_button, ""),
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
    fun drawerSelectsTrash() {
        val activity = launchActivity()
        val navMenu = navigationView(activity).menu

        navMenu.performIdentifierAction(TagsAdapter.TRASH_ID, 0)
        ScreenshotHarness.settle()

        assertEquals(appContext().getString(R.string.trash), activity.supportActionBar?.title?.toString())
        assertFalse(activity.getNoteListFragment().isLongClickable())
        assertEquals(appContext().getString(R.string.empty_notes_trash), emptyText(activity))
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

    private fun setAccountRequired(required: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, required)
            .commit()
    }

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

    private fun refreshSequenceOf(viewModel: NoteListViewModel): Long =
        viewModel.field<Long>(NoteListViewModel::class.java, "refreshSequence")

    private fun findTextViewWithId(root: View?, id: Int): TextView? {
        if (root == null) return null
        if (root.id == id && root is TextView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findTextViewWithId(root.getChildAt(i), id)?.let { return it }
            }
        }
        return null
    }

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