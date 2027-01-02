package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.database.MatrixCursor
import android.os.Looper
import android.view.Window
import android.view.WindowManager
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotCollaboratorsRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.Bucket.ObjectCursor
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.wheneverBlocking
import org.mockito.listeners.MockCreationListener
import org.mockito.mock.MockCreationSettings
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.wordpress.passcodelock.AndroidKeyStorePasscodeKeyProvider
import org.wordpress.passcodelock.AppLockManager

/**
 * Verifies that FLAG_SECURE follows the Passcode Lock state on all sensitive activities and
 * separate dialog windows, while keeping AboutActivity unconditionally protected.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SensitiveWindowFlagTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val controllers = mutableListOf<ActivityController<out Activity>>()
    private val scenarios = mutableListOf<ActivityScenario<out Activity>>()

    private val tag = Tag(TAG_KEY).apply { name = "Work" }

    private val bucketStubber = object : MockCreationListener {
        override fun onMockCreated(mock: Any, settings: MockCreationSettings<*>) {
            if (mock !is Bucket<*>) return
            Mockito.doAnswer { invocation ->
                if (invocation.getArgument<String>(0) == TAG_KEY) {
                    tag
                } else {
                    throw BucketObjectMissingException()
                }
            }.`when`(mock).getObject(Mockito.anyString())
        }
    }

    @Before
    fun setUp() {
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        AppLockManager.getInstance().setCurrentAppLock(SimplenoteAppLock(application))
        setPasscode(false)
        Mockito.framework().addListener(bucketStubber)
    }

    @After
    fun tearDown() {
        Mockito.framework().removeListener(bucketStubber)
        setPasscode(false)
        scenarios.forEach { it.close() }
        scenarios.clear()
        controllers.forEach { controller ->
            if (!controller.get().isDestroyed) {
                controller.pause().stop().destroy()
            }
        }
        controllers.clear()
        ScreenshotDataOverrides.simperium = null
        ScreenshotDataOverrides.notesRepository = null
        idle()
    }

    @Test
    fun noteWidgetDarkConfigureActivityAndPickerDialogFollowPasscode() {
        configureSignedInWidgetRepository()
        setPasscode(true)

        val intent = Intent(application, NoteWidgetDarkConfigureActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, WIDGET_ID)
        val controller = Robolectric.buildActivity(NoteWidgetDarkConfigureActivity::class.java, intent)
            .also { controllers.add(it) }
            .setup()
        idle()

        val activity = controller.get()
        val dialogWindow = activity.dialogWindow
        assertNotNull("Picker dialog window must exist", dialogWindow)
        assertTrue("NoteWidgetDarkConfigureActivity must set FLAG_SECURE when locked", activity.window.isSecure())
        assertTrue(
            "BaseNoteWidgetConfigureActivity.mDialog must set FLAG_SECURE when locked",
            dialogWindow!!.isSecure(),
        )

        controller.pause()
        setPasscode(false)
        controller.resume()
        idle()

        assertEquals(false, activity.window.isSecure())
        assertEquals(false, dialogWindow.isSecure())

        controller.pause()
        setPasscode(true)
        controller.resume()
        idle()

        assertTrue(activity.window.isSecure())
        assertTrue(dialogWindow.isSecure())
    }

    @Test
    fun collaboratorsActivityAndComposeDialogsFollowPasscode() {
        setPasscode(true)
        val intent = Intent(application, CollaboratorsActivity::class.java)
            .putExtra(CollaboratorsActivity.NOTE_ID_ARG, ScreenshotCollaboratorsRepository.NOTE_WITH_COLLABORATORS)
        val controller = Robolectric.buildActivity(CollaboratorsActivity::class.java, intent)
            .also { controllers.add(it) }
            .setup()
        composeRule.waitForIdle()

        val activity = controller.get()
        assertTrue("CollaboratorsActivity must set FLAG_SECURE when locked", activity.window.isSecure())

        // Open AddCollaboratorDialog and verify its Compose dialog window is secure.
        composeRule.onNodeWithContentDescription(application.getString(R.string.add_collaborator)).performClick()
        composeRule.waitForIdle()
        val addDialog = ShadowDialog.getLatestDialog()
        assertNotNull(addDialog)
        assertTrue(addDialog.isShowing)
        assertTrue("AddCollaboratorDialog must set FLAG_SECURE when locked", addDialog.window!!.isSecure())

        // Toggling passcode off and resuming updates both activity and open Compose dialog.
        controller.pause()
        setPasscode(false)
        controller.resume()
        composeRule.waitForIdle()

        assertEquals(false, activity.window.isSecure())
        assertEquals(false, addDialog.window!!.isSecure())

        // Dismiss AddCollaboratorDialog and verify RemoveCollaboratorDialog follows passcode.
        composeRule.onNodeWithText(application.getString(R.string.cancel)).performClick()
        composeRule.waitForIdle()

        controller.pause()
        setPasscode(true)
        controller.resume()
        composeRule.waitForIdle()

        composeRule.onAllNodesWithContentDescription(application.getString(R.string.remove_collaborator))[0]
            .performClick()
        composeRule.waitForIdle()
        val removeDialog = ShadowDialog.getLatestDialog()
        assertNotNull(removeDialog)
        assertTrue(removeDialog.isShowing)
        assertTrue("RemoveCollaboratorDialog must set FLAG_SECURE when locked", removeDialog.window!!.isSecure())

        controller.pause()
        setPasscode(false)
        controller.resume()
        composeRule.waitForIdle()

        assertEquals(false, removeDialog.window!!.isSecure())
    }

    @Test
    fun wordPressDialogFragmentFollowsPasscode() {
        val scenario = launchTagsHost()
        setPasscode(true)
        leaveAndReturn(scenario)

        lateinit var fragment: WordPressDialogFragment
        scenario.onActivity { host ->
            fragment = WordPressDialogFragment.newInstance("note-1")
            fragment.show(host.supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
        }
        idle()

        assertTrue(fragment.requireDialog().isShowing)
        assertTrue(
            "WordPressDialogFragment.dialog must set FLAG_SECURE when locked",
            fragment.requireDialog().window!!.isSecure(),
        )

        leaveAndReturn(scenario) { setPasscode(false) }
        assertEquals(false, fragment.requireDialog().window!!.isSecure())

        leaveAndReturn(scenario) { setPasscode(true) }
        assertTrue(fragment.requireDialog().window!!.isSecure())
    }

    @Test
    fun tagDialogFragmentFollowsPasscode() {
        val scenario = launchTagsHost()
        setPasscode(true)
        leaveAndReturn(scenario)

        lateinit var fragment: TagDialogFragment
        scenario.onActivity { host ->
            fragment = TagDialogFragment(tag)
            fragment.show(host.supportFragmentManager, TagDialogFragment.DIALOG_TAG)
        }
        idle()

        assertTrue(fragment.requireDialog().isShowing)
        assertTrue(
            "TagDialogFragment.dialog must set FLAG_SECURE when locked",
            fragment.requireDialog().window!!.isSecure(),
        )

        leaveAndReturn(scenario) { setPasscode(false) }
        assertEquals(false, fragment.requireDialog().window!!.isSecure())

        leaveAndReturn(scenario) { setPasscode(true) }
        assertTrue(fragment.requireDialog().window!!.isSecure())
    }

    @Test
    fun addTagActivityFollowsPasscode() {
        setPasscode(true)
        val scenario = ActivityScenario.launch(AddTagActivity::class.java).also { scenarios.add(it) }
        idle()

        scenario.onActivity { activity ->
            assertTrue("AddTagActivity must set FLAG_SECURE when locked", activity.window.isSecure())
        }

        leaveAndReturn(scenario) { setPasscode(false) }
        scenario.onActivity { activity ->
            assertEquals(false, activity.window.isSecure())
        }

        leaveAndReturn(scenario) { setPasscode(true) }
        scenario.onActivity { activity ->
            assertTrue(activity.window.isSecure())
        }
    }

    @Test
    fun aboutActivityKeepsFlagSecureEvenWhenPasscodeIsOff() {
        setPasscode(false)
        val scenario = ActivityScenario.launch(AboutActivity::class.java).also { scenarios.add(it) }
        idle()

        val appLock = AppLockManager.getInstance().getAppLock() as SimplenoteAppLock
        scenario.onActivity { activity ->
            assertTrue("AboutActivity must unconditionally set FLAG_SECURE", activity.window.isSecure())
            appLock.onActivityResumed(activity)
            assertTrue("SimplenoteAppLock must not clear FLAG_SECURE on AboutActivity", activity.window.isSecure())
        }
    }

    @Test
    fun simplenoteAppLockSetsFlagSecureOnResumedActivityWhenLocked() {
        val appLock = AppLockManager.getInstance().getAppLock() as SimplenoteAppLock
        val activity = Robolectric.buildActivity(Activity::class.java).also { controllers.add(it) }.create().get()

        setPasscode(true)
        appLock.onActivityResumed(activity)
        assertTrue(activity.window.isSecure())

        setPasscode(false)
        appLock.onActivityResumed(activity)
        assertEquals(false, activity.window.isSecure())
    }

    private fun launchTagsHost(): ActivityScenario<TagsActivity> =
        ActivityScenario.launch(TagsActivity::class.java).also {
            scenarios.add(it)
            idle()
        }

    private fun leaveAndReturn(
        scenario: ActivityScenario<out Activity>,
        meanwhile: () -> Unit = {},
    ) {
        scenario.moveToState(Lifecycle.State.CREATED)
        meanwhile()
        scenario.moveToState(Lifecycle.State.RESUMED)
        idle()
    }

    private fun configureSignedInWidgetRepository() {
        val signedInUser = mock<User> { on { status } doReturn User.Status.AUTHORIZED }
        ScreenshotDataOverrides.simperium = mock<Simperium> { on { user } doReturn signedInUser }
        val repository = mock<NotesRepository>()
        wheneverBlocking { repository.search(any()) }.thenAnswer {
            NoteQueryResult.Notes(fakeCursor(listOf("Secret Title" to "Private preview")), searchSnapshot = null)
        }
        ScreenshotDataOverrides.notesRepository = repository
    }

    private fun fakeCursor(rows: List<Pair<String, String>>): ObjectCursor<Note> {
        val matrix = MatrixCursor(arrayOf("_id", Note.TITLE_INDEX_NAME, Note.CONTENT_PREVIEW_INDEX_NAME))
        rows.forEachIndexed { index, (title, snippet) ->
            matrix.addRow(arrayOf<Any>(index.toLong() + 1L, title, snippet))
        }
        return object : ObjectCursor<Note>, android.database.Cursor by matrix {
            override fun getSimperiumKey(): String = "note-${matrix.position}"

            override fun getObject(): Note = Note("note-${matrix.position}").apply {
                val (title, snippet) = rows[matrix.position]
                content = "$title\n$snippet"
            }
        }
    }

    private fun setPasscode(isOn: Boolean) {
        val appLock = AppLockManager.getInstance().getAppLock()!!
        assertTrue(appLock.setPassword(if (isOn) PIN else null))
        assertEquals(isOn, appLock.isPasswordLocked())
    }

    private fun Window.isSecure(): Boolean =
        (attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private companion object {
        const val PIN = "1234"
        const val TAG_KEY = "work-tag"
        const val WIDGET_ID = 42
    }
}
