package com.automattic.simplenote

import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.Executor

/** The "already logged in" dialog of a login link, after the system has rebuilt the note list. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class LoginLinkDialogRestoreTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun aClosedDialogStaysClosedAfterARecreate() {
        val controller = Robolectric.buildActivity(NotesActivity::class.java, linkIntent()).create()
        signIn(controller.get())
        controller.start().postCreate(null).resume().visible()
        closeDialog()

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        assertNoDialog()
    }

    @Test
    fun aClosedDialogStaysClosedInANewProcess() {
        val state = Bundle()
        val controller = Robolectric.buildActivity(NotesActivity::class.java, linkIntent()).create()
        signIn(controller.get())
        controller.start().postCreate(null).resume().visible()
        closeDialog()
        controller.pause().stop().saveInstanceState(state).destroy()

        // The system keeps its own copy of the intent, so what the app removed from it is there again.
        val savedState = throughParcel(state)
        val restored = Robolectric.buildActivity(NotesActivity::class.java, throughParcel(linkIntent()))
            .create(savedState)
        signIn(restored.get())
        restored.start().restoreInstanceState(savedState).postCreate(savedState).resume().visible()
        shadowOf(Looper.getMainLooper()).idle()

        assertNoDialog()
    }

    // Back ended the list, so there is no saved state, only the first intent with the flag Recents adds.
    @Test
    fun aClosedDialogStaysClosedWhenOpenedAgainFromRecents() {
        openFromRecents(linkIntent())

        assertNoDialog()
    }

    private fun openFromRecents(intent: Intent): NotesActivity {
        intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        val controller = Robolectric.buildActivity(NotesActivity::class.java, intent).create()
        signIn(controller.get())
        controller.start().postCreate(null).resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return controller.get()
    }

    private fun closeDialog() {
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog?
        assertNotNull(dialog)
        assertTrue(dialog!!.isShowing)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(dialog.isShowing)
        ShadowDialog.reset()
    }

    private fun assertNoDialog() {
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog?
        assertEquals(null, dialog?.findViewById<TextView>(android.R.id.message)?.text?.toString())
    }

    private fun signIn(activity: NotesActivity) {
        val signedInUser = mock<User> { on { email } doReturn "user@example.com" }
        activity.mSimperium = mock<Simperium> {
            on { needsAuthorization() } doReturn false
            on { user } doReturn signedInUser
        }
        activity.notesRepository = mock<NotesRepository>()
    }

    private fun linkIntent() = Intent(ApplicationProvider.getApplicationContext(), NotesActivity::class.java)
        .putExtra(NotesActivity.KEY_ALREADY_LOGGED_IN, true)

    private fun throughParcel(bundle: Bundle): Bundle = copy(bundle).also { it.classLoader = javaClass.classLoader }

    private fun throughParcel(intent: Intent): Intent {
        val parcel = Parcel.obtain()
        intent.writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        return Intent.CREATOR.createFromParcel(parcel).also { parcel.recycle() }
    }

    private fun copy(bundle: Bundle): Bundle {
        val parcel = Parcel.obtain()
        parcel.writeBundle(bundle)
        parcel.setDataPosition(0)
        return parcel.readBundle(javaClass.classLoader)!!.also { parcel.recycle() }
    }
}
