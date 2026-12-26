package com.automattic.simplenote

import android.os.Looper
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.AuthUtils
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Log out and sign-in results that arrive after Settings was stopped or rebuilt. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = SETTINGS_TALL)
class SettingsAccountFlowTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val user = mock<User> { on { email } doReturn "user@example.com" }
    private val simperium = mock<Simperium> { on { user } doReturn user }
    private val preferences = mock<Preferences>()
    private val preferencesBucket = mock<Bucket<Preferences>>()
    private val notesRepository = mock<NotesRepository>()
    private val settings = SettingsRobot(simperium, preferencesBucket, notesRepository, mock<TagsRepository>())
    private val answer = CompletableDeferred<Boolean>()

    private lateinit var analytics: MockedStatic<AnalyticsTracker>
    private lateinit var authUtils: MockedStatic<AuthUtils>

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenReturn(preferences)
        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doSuspendableAnswer { answer.await() } }
        analytics = mockStatic(AnalyticsTracker::class.java)
        authUtils = mockStatic(AuthUtils::class.java)
    }

    @After
    fun tearDown() {
        SettingsRobot.reset()
        authUtils.close()
        analytics.close()
    }

    @Test
    fun aCheckThatEndsWhileSettingsIsStoppedNeverLogsOut() {
        settings.launch()
        settings.tap("pref_key_authenticate")

        settings.controller.pause().stop()
        answer.complete(false)
        idle()
        settings.controller.restart().start().resume()
        idle()

        assertNothingHappened()
    }

    @Test
    fun aCheckThatEndsOnceSettingsIsBackNeverLogsOut() {
        settings.launch()
        settings.tap("pref_key_authenticate")

        settings.controller.pause().stop()
        settings.controller.restart().start().resume()
        answer.complete(false)
        idle()

        assertNothingHappened()
    }

    @Test
    fun aCheckThatEndsAfterARebuildNeverLogsOut() {
        settings.launch()
        settings.tap("pref_key_authenticate")

        settings.recreate()
        answer.complete(false)
        idle()

        assertNothingHappened()
    }

    @Test
    fun aSignInThatEndsAfterARebuildUpdatesTheNewScreen() {
        whenever(simperium.needsAuthorization()).thenReturn(true)
        settings.launch()
        settings.recreate()

        settings.userStatusListener.onUserStatusChange(User.Status.AUTHORIZED)
        idle()

        assertEquals(settings.activity.getString(R.string.log_out), settings.title("pref_key_authenticate"))
        assertTrue(settings.isShown("pref_key_delete_account"))
    }

    private fun assertNothingHappened() {
        authUtils.verify({ AuthUtils.logOut(any(), any()) }, never())
        assertNull(SettingsRobot.latestDialogOrNull())
        assertFalse(settings.activity.isFinishing)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
