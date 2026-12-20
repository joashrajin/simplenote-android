package com.automattic.simplenote

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTrackerNosara
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.Simperium
import com.simperium.client.User
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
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
 * and opens the note list, which asks for a login. The production Simplenote application runs, because the editor
 * loads its note from the application's notes bucket. Robolectric's Bouncy Castle refuses version 1 BKS key stores
 * unless told otherwise, and the Simperium client loads one for its pinned certificates. The editor's session is a
 * mock: a token on the real client would make the buckets, which start when an activity resumes, try to connect.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorActivityLoggedOutTest {
    private lateinit var application: Simplenote
    private var controller: ActivityController<NoteEditorActivity>? = null

    // A user with no token reports NOT_AUTHORIZED, and so does a rejected token until the note list logs out.
    private var hasToken = false
    private var userStatus = User.Status.NOT_AUTHORIZED
    private var userEmail: String? = null
    private val user = mock<User> {
        on { status } doAnswer { userStatus }
        on { hasAccessToken() } doAnswer { hasToken }
        on { email } doAnswer { userEmail }
    }
    private val simperium = mock<Simperium> { on { user } doReturn user }

    @Before
    fun storeNote() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = "Old account's note"
        note.save()
    }

    @After
    fun closeEditor() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        controller = null
        // The user mock's answer holds this test, which holds the mocks, so they would keep their calls, and the
        // activity with them, for the rest of the test run.
        reset(user, simperium)
        dropApplicationTrackers()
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
        assertEquals(application.packageName, noteList.component?.packageName)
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

    // Another account logged in elsewhere, e.g. from the note list after a logout, while a widget's editor waited.
    @Test
    fun anEditorFromAnotherAccountClosesWhenItComesBack() {
        signIn(ACCOUNT_A)
        val controller = open()
        controller.pause().stop()

        signIn(ACCOUNT_B)
        controller.restart().resume()
        idle()

        assertTrue(controller.get().isFinishing)
        assertEquals(application.packageName, shadowOf(controller.get()).nextStartedActivity?.component?.packageName)
    }

    @Test
    fun anEditorRecreatedFromItsSavedStateStillKnowsItsAccount() {
        signIn(ACCOUNT_A)
        val first = open()
        val savedState = Bundle()
        first.pause().stop().saveInstanceState(savedState).destroy()

        signIn(ACCOUNT_B)
        val recreated = open(savedState)

        assertTrue(recreated.get().isFinishing)
    }

    // Notes written without an account are kept when one logs in, so the editor goes on with its note.
    @Test
    fun anEditorOpenedWithoutAnAccountStaysOpenAfterALogin() {
        val controller = open()
        controller.pause().stop()

        signIn(ACCOUNT_B)
        controller.restart().resume()
        idle()

        assertFalse(controller.get().isFinishing)
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    @Test
    fun anEditorStaysOpenForTheSameAccountInAnotherCase() {
        signIn(ACCOUNT_A)
        val controller = open()
        controller.pause().stop()

        signIn(ACCOUNT_A.uppercase())
        controller.restart().resume()
        idle()

        assertFalse(controller.get().isFinishing)
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    // The application registers an analytics tracker, which holds the application and its last activity, in a list
    // that outlives the test. Dropping the applications' trackers lets them go.
    private fun dropApplicationTrackers() {
        val field = AnalyticsTracker::class.java.getDeclaredField("TRACKERS").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val trackers = field.get(null) as MutableList<Any?>
        trackers.removeAll { it is AnalyticsTrackerNosara }
    }

    private fun signIn(email: String) {
        hasToken = true
        userStatus = User.Status.AUTHORIZED
        userEmail = email
    }

    private fun open(savedState: Bundle? = null): ActivityController<NoteEditorActivity> {
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
        val opened = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).create(savedState)
        opened.get().mSimperium = simperium
        opened.start()
        if (savedState != null) {
            opened.restoreInstanceState(savedState)
        }
        opened.postCreate(savedState).resume().visible()
        controller = opened
        idle()
        return opened
    }

    private fun setAccountRequired(required: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, required)
            .commit()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_KEY = "logged-out-editor-note"
        private const val ACCOUNT_A = "a@example.com"
        private const val ACCOUNT_B = "b@example.com"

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
