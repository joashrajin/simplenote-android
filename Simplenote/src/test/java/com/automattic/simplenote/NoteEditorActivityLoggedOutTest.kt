package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.reset
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * An editor opened from a widget or a link can sit in a task of its own, so a logout elsewhere, e.g. from Settings,
 * leaves it open on the old account's note. When it comes back with no user while an account is required, it closes
 * and opens the note list, which asks for a login.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteEditorActivityLoggedOutTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private var controller: ActivityController<NoteEditorActivity>? = null

    // A user with no token reports NOT_AUTHORIZED, and so does a rejected token until the note list logs out.
    private var hasToken = false
    private val user = mock<User> {
        on { status } doReturn User.Status.NOT_AUTHORIZED
        on { hasAccessToken() } doAnswer { hasToken }
    }
    private val simperium = mock<Simperium> { on { user } doReturn user }

    @Before
    fun setUp() {
        ScreenshotDataOverrides.simperium = simperium
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
    }

    @After
    fun tearDown() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        controller = null
        ScreenshotDataOverrides.simperium = null
        // The user mock's answer holds this test, which holds the mocks, so they would keep their calls, and the
        // activity with them, for the rest of the test run.
        reset(user, simperium)
    }

    @Test
    fun anEditorThatComesBackAfterALogoutClosesAndOpensTheNoteList() {
        setAccountRequired(true)
        hasToken = true
        val controller = open()
        assertFalse(controller.get().isFinishing)
        controller.pause().stop()

        // Settings, or a passcode reset, logged out in another task.
        hasToken = false
        controller.restart().resume()
        idle()

        assertTrue(controller.get().isFinishing)
        val noteList = checkNotNull(shadowOf(controller.get()).nextStartedActivity)
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP, noteList.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP)
        assertEquals(controller.get().packageName, noteList.component?.packageName)
    }

    @Test
    fun anEditorWithoutAnAccountStaysOpen() {
        setAccountRequired(false)

        val controller = open()

        assertFalse(controller.get().isFinishing)
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    // The note list handles a rejected login once the user is back on it, after the editor saved its text.
    @Test
    fun anEditorStaysOpenWhileTheLoginIsRejected() {
        setAccountRequired(true)
        hasToken = true

        val controller = open()

        assertFalse(controller.get().isFinishing)
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    private fun open(): ActivityController<NoteEditorActivity> {
        val intent = Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        val opened = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        controller = opened
        idle()
        return opened
    }

    private fun setAccountRequired(required: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, required)
            .commit()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private companion object {
        const val NOTE_KEY = "logged-out-editor-note"
    }
}
