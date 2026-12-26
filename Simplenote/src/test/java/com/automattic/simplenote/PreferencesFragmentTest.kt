package com.automattic.simplenote

import android.app.Activity
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import androidx.annotation.StringRes
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.AppLocalesStorageHelper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.AccountNetworkUtils
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.DeleteAccountRequestHandler
import com.automattic.simplenote.utils.NetworkUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SimplenoteProgressDialogFragment
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNotNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Characterizes PreferencesFragment as hosted by PreferencesActivity: the preference click and change handlers, the
 * results of the import, export and unsynced-export documents, and the summaries and visibility that follow account
 * state. [SettingsRobot] does everything that depends on how the screen is built, and provides the mocked Simperium,
 * bucket and repositories. Document results go through the activity, so these tests hold whether the screen uses
 * startActivityForResult or the Activity Result API.
 *
 * Export file writing for openForOverwrite lives in PreferencesFragmentExportTest; the activity's own wiring lives in
 * PreferencesActivityTest.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = SETTINGS_TALL)
class PreferencesFragmentTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    // Unused by the View screen. A Compose one needs it, and having it now keeps the tests the same for both.
    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val user = mock<User> {
        on { email } doReturn EMAIL
        on { accessToken } doReturn TOKEN
    }
    private val simperium = mock<Simperium> { on { user } doReturn user }
    private val preferences = mock<Preferences>()
    private val preferencesBucket = mock<Bucket<Preferences>>()
    private val notesRepository = mock<NotesRepository>()
    private val tagsRepository = mock<TagsRepository>()

    private lateinit var analytics: MockedStatic<AnalyticsTracker>
    private val settings = SettingsRobot(simperium, preferencesBucket, notesRepository, tagsRepository)
    private val controller: ActivityController<PreferencesActivity> get() = settings.controller
    private val activity: PreferencesActivity get() = settings.activity

    @Before
    fun setUp() {
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenReturn(preferences)
        analytics = mockStatic(AnalyticsTracker::class.java)
        ImportDocumentsProvider.root = tempFolder.root
        Robolectric.setupContentProvider(ImportDocumentsProvider::class.java, DOCUMENTS_AUTHORITY)
        shadowOf(MimeTypeMap.getSingleton()).apply {
            addExtensionMimeTypeMapping("txt", "text/plain")
            addExtensionMimeTypeMapping("json", "application/json")
            addExtensionMimeTypeMapping("pdf", "application/pdf")
        }
    }

    @After
    fun tearDown() {
        SettingsRobot.reset()
        analytics.close()
    }

    // Account state

    @Test
    fun signedInAccountShowsTheEmailLogOutAndDeleteAccount() {
        launch(needsAuthorization = false)

        assertEquals(EMAIL, settings.summary("pref_key_authenticate"))
        assertEquals(activity.getString(R.string.log_out), settings.title("pref_key_authenticate"))
        assertTrue(settings.isShown("pref_key_delete_account"))
    }

    @Test
    fun signedOutAccountShowsLogInAndHidesDeleteAccount() {
        launch(needsAuthorization = true)

        assertEquals(activity.getString(R.string.log_in), settings.title("pref_key_authenticate"))
        assertFalse(settings.isShown("pref_key_delete_account"))
    }

    @Test
    fun registersItselfForUserStatusAndCreationCallbacks() {
        launch()

        verify(simperium).setUserStatusChangeListener(isNotNull())
        verify(simperium).setOnUserCreatedListener(isNotNull())
    }

    @Test
    fun authorizedStatusRetitlesToLogOutAndTracksTheSignIn() {
        launch(needsAuthorization = true)

        settings.userStatusListener.onUserStatusChange(User.Status.AUTHORIZED)
        idle()

        assertEquals(activity.getString(R.string.log_out), settings.title("pref_key_authenticate"))
        assertTrue(settings.isShown("pref_key_delete_account"))
        analytics.verify { AnalyticsTracker.refreshMetadata(EMAIL) }
        analytics.verify {
            AnalyticsTracker.track(
                Stat.USER_SIGNED_IN,
                AnalyticsTracker.CATEGORY_USER,
                "signed_in_from_preferences_activity",
            )
        }
    }

    @Test
    fun otherStatusesLeaveTheTitleAndTrackNothing() {
        launch(needsAuthorization = true)

        settings.userStatusListener.onUserStatusChange(User.Status.NOT_AUTHORIZED)
        idle()

        assertEquals(activity.getString(R.string.log_in), settings.title("pref_key_authenticate"))
        analytics.verify({ AnalyticsTracker.refreshMetadata(any()) }, never())
    }

    @Test
    fun userCreationIsTracked() {
        launch()

        settings.userCreatedListener.onUserCreated(user)

        analytics.verify {
            AnalyticsTracker.track(
                Stat.USER_ACCOUNT_CREATED,
                AnalyticsTracker.CATEGORY_USER,
                "account_created_from_preferences_activity",
            )
        }
    }

    @Test
    fun sustainerIconStaysHiddenForNonSustainers() {
        whenever(preferences.wasSustainer).thenReturn(false)
        launch()

        assertFalse(settings.isShown("pref_key_sustainer_icon"))
    }

    @Test
    fun sustainerIconStaysHiddenWithoutAPreferencesObject() {
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenThrow(BucketObjectMissingException())
        whenever(preferencesBucket.newObject(PREFERENCES_OBJECT_KEY)).thenReturn(mock())
        launch()

        assertFalse(settings.isShown("pref_key_sustainer_icon"))
    }

    @Test
    fun sustainerIconTogglesTheLauncherAliases() {
        whenever(preferences.wasSustainer).thenReturn(true)
        launch()

        assertTrue(settings.isShown("pref_key_sustainer_icon"))

        val packageManager = activity.packageManager
        val main = ComponentName(COMPONENT_PACKAGE, "com.automattic.simplenote.NotesActivity")
        val sustainer = ComponentName(COMPONENT_PACKAGE, "com.automattic.simplenote.NotesActivitySustainerAlias")

        assertTrue(settings.choose("pref_key_sustainer_icon", true))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, packageManager.getComponentEnabledSetting(main))
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            packageManager.getComponentEnabledSetting(sustainer),
        )

        assertTrue(settings.choose("pref_key_sustainer_icon", false))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, packageManager.getComponentEnabledSetting(main))
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            packageManager.getComponentEnabledSetting(sustainer),
        )
    }

    @Test
    fun analyticsSwitchMirrorsTheStoredPreference() {
        whenever(preferences.analyticsEnabled).thenReturn(false)
        launch()

        assertFalse(settings.isChecked("pref_key_analytics_switch"))
    }

    @Test
    fun aMissingPreferencesObjectIsNotCreatedByOpeningSettings() {
        whenever(preferencesBucket.get(PREFERENCES_OBJECT_KEY)).thenThrow(BucketObjectMissingException())
        launch()

        assertTrue(settings.isChecked("pref_key_analytics_switch"))
        verify(preferencesBucket, never()).newObject(PREFERENCES_OBJECT_KEY)
    }

    @Test
    fun analyticsSwitchChangeSavesThePreference() {
        launch()

        assertTrue(settings.choose("pref_key_analytics_switch", false))

        verify(preferences).analyticsEnabled = false
        verify(preferences).save()
    }

    @Test
    fun analyticsSummaryLinksToTheCookiePolicy() {
        launch()

        val links = settings.summaryLinks("pref_key_analytics_enabled_summary")
        assertNotNull(links)
        assertEquals(listOf("https://automattic.com/cookies"), links)
    }

    @Test
    fun styleSummaryNamesTheSelectedStyle() {
        launch()

        assertEquals(
            PrefUtils.getStyleNameFromIndexSelected(activity),
            settings.summary("pref_key_style"),
        )
    }

    // Click handlers

    @Test
    fun logInStartsAuthenticationForResult() {
        launch(needsAuthorization = true)

        assertTrue(click("pref_key_authenticate"))

        val started = shadowOf(activity).nextStartedActivityForResult
        assertEquals(ComponentName(activity, SimplenoteAuthenticationActivity::class.java), started.intent.component)
    }

    @Test
    fun logOutWithoutUnsyncedNotesSignsOutAndFinishes() {
        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doReturn false }
        mockStatic(AuthUtils::class.java).use { authUtils ->
            authUtils.`when`<Any> { AuthUtils.logOut(any(), any()) }.thenAnswer { invocation ->
                invocation.getArgument<Runnable>(1).run()
                null
            }
            launch(needsAuthorization = false)

            assertTrue(click("pref_key_authenticate"))
            idle()

            authUtils.verify { AuthUtils.logOut(any(), any()) }
        }
        analytics.verify {
            AnalyticsTracker.track(Stat.USER_SIGNED_OUT, AnalyticsTracker.CATEGORY_USER, "preferences_sign_out_button")
        }
        assertTrue(activity.isFinishing)
        assertNull(SettingsRobot.latestDialogOrNull())
    }

    @Test
    fun logOutIgnoresDuplicateTapWhileLogoutIsInFlightAndWaitsToFinish() {
        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doReturn false }
        mockStatic(AuthUtils::class.java).use { authUtils ->
            var pendingCallback: Runnable? = null
            authUtils.`when`<Any> { AuthUtils.logOut(any(), any()) }.thenAnswer { invocation ->
                pendingCallback = invocation.getArgument(1)
                null
            }
            launch(needsAuthorization = false)

            assertTrue(click("pref_key_authenticate"))
            idle()
            assertFalse(activity.isFinishing)

            assertTrue(click("pref_key_authenticate"))
            idle()

            authUtils.verify({ AuthUtils.logOut(any(), any()) }, times(1))

            pendingCallback!!.run()
            assertTrue(activity.isFinishing)
        }
    }

    @Test
    fun logOutHandlesDestroyedActivitySafelyWhenCallbackFires() {
        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doReturn false }
        mockStatic(AuthUtils::class.java).use { authUtils ->
            var pendingCallback: Runnable? = null
            authUtils.`when`<Any> { AuthUtils.logOut(any(), any()) }.thenAnswer { invocation ->
                pendingCallback = invocation.getArgument(1)
                null
            }
            launch(needsAuthorization = false)

            assertTrue(click("pref_key_authenticate"))
            idle()

            controller.pause().stop().destroy()
            pendingCallback!!.run()
        }
    }

    @Test
    fun logOutWithUnsyncedNotesWarnsFirst() {
        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doReturn true }
        mockStatic(AuthUtils::class.java).use { authUtils ->
            authUtils.`when`<Any> { AuthUtils.logOut(any(), any()) }.thenAnswer { invocation ->
                invocation.getArgument<Runnable>(1).run()
                null
            }
            launch(needsAuthorization = false)

            click("pref_key_authenticate")
            idle()

            val dialog = SettingsRobot.latestDialog()
            assertEquals(activity.getString(R.string.unsynced_notes_message), dialog.message)
            assertEquals(activity.getString(R.string.log_out_anyway), dialog.label(DialogButton.POSITIVE))
            assertEquals(
                activity.getString(R.string.export_unsynced_notes),
                dialog.label(DialogButton.NEUTRAL),
            )
            assertEquals(activity.getString(R.string.cancel), dialog.label(DialogButton.NEGATIVE))
            authUtils.verify({ AuthUtils.logOut(any(), any()) }, never())

            dialog.tap(DialogButton.POSITIVE)
            idle()

            authUtils.verify { AuthUtils.logOut(any(), any()) }
        }
        assertTrue(activity.isFinishing)
    }

    // Building Settings for the first time saves the Theme default. That is no theme change, so the screen must still
    // be there for what it asked for.
    @Test
    fun theFirstVisitKeepsTheFileToExportTo() {
        forgetTheTheme()
        val alpha = note("a", "Alpha")
        notesRepository.stub { onBlocking { allNotesForExport() } doReturn listOf(alpha) }
        val file = tempFolder.newFile("export.json")
        launch()
        click("pref_key_export")

        deliverAfterStop(Uri.fromFile(file))
        awaitTransfers()

        assertEquals("a", JSONObject(file.readText()).getJSONArray("activeNotes").getJSONObject(0).getString("id"))
    }

    @Test
    fun theFirstVisitKeepsTheFileToImport() {
        forgetTheTheme()
        val note = mock<Note> { on { tags } doReturn arrayListOf() }
        whenever(notesRepository.noteForImport("imported note\n")).thenReturn(note)
        launch()
        click("pref_key_import")

        deliverAfterStop(fileUri("notes.txt", "imported note"))
        awaitTransfers()

        assertEquals(
            activity.resources.getQuantityString(R.plurals.import_message_success_count, 1, 1),
            settings.snackbarText() ?: ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun theFirstVisitKeepsTheFileForUnsyncedNotes() {
        forgetTheTheme()
        val alpha = note("a", "Alpha", isNew = true)
        notesRepository.stub {
            onBlocking { hasUnsyncedNotes() } doReturn true
            onBlocking { allNotesForExport() } doReturn listOf(alpha)
        }
        val file = tempFolder.newFile("unsynced.json")
        mockStatic(AuthUtils::class.java).use {
            launch(needsAuthorization = false)
            click("pref_key_authenticate")
            idle()
            SettingsRobot.latestDialog().tap(DialogButton.NEUTRAL)
            idle()

            deliverAfterStop(Uri.fromFile(file))
            awaitTransfers()
        }

        assertEquals("a", JSONObject(file.readText()).getJSONArray("activeNotes").getJSONObject(0).getString("id"))
    }

    @Test
    fun theFirstVisitStaysForTheLoginItStarted() {
        forgetTheTheme()
        launch(needsAuthorization = true)
        click("pref_key_authenticate")

        deliverAfterStop(Uri.EMPTY)
    }

    @Test
    fun logOutClickAfterDetachIsIgnored() {
        launch()
        assertFalse(settings.tapAfterScreenRemoved("pref_key_authenticate"))
        assertNull(shadowOf(activity).peekNextStartedActivity())
    }

    @Test
    fun deleteAccountTracksAndAsksForConfirmation() {
        launch()

        assertTrue(click("pref_key_delete_account"))

        analytics.verify {
            AnalyticsTracker.track(
                Stat.USER_ACCOUNT_DELETE_REQUESTED,
                AnalyticsTracker.CATEGORY_USER,
                "preferences_delete_account_button",
            )
        }
        val dialog = SettingsRobot.latestDialog()
        assertEquals(activity.getString(R.string.delete_account_email_message, EMAIL), dialog.message)
        assertEquals(activity.getString(R.string.delete_account), dialog.label(DialogButton.POSITIVE))
        assertEquals(activity.getString(R.string.cancel), dialog.label(DialogButton.NEGATIVE))
    }

    @Test
    fun confirmedDeleteAccountSendsTheRequestAndReportsSuccess() {
        mockStatic(NetworkUtils::class.java).use { network ->
            mockStatic(AccountNetworkUtils::class.java).use { accountNetwork ->
                network.`when`<Boolean> { NetworkUtils.isNetworkAvailable(any()) }.thenReturn(true)
                launch()

                click("pref_key_delete_account")
                SettingsRobot.latestDialog().tap(DialogButton.POSITIVE)
                idle()

                val handler = argumentCaptor<DeleteAccountRequestHandler>()
                accountNetwork.verify {
                    AccountNetworkUtils.makeDeleteAccountRequest(eq(EMAIL), eq(TOKEN), handler.capture())
                }

                handler.firstValue.onSuccess()
                idle()
            }
        }
        analytics.verify {
            AnalyticsTracker.track(
                Stat.USER_ACCOUNT_DELETE_REQUESTED,
                AnalyticsTracker.CATEGORY_USER,
                "delete_account_request_success",
            )
        }
        assertEquals(activity.getString(R.string.account_deletion_message, EMAIL), SettingsRobot.latestDialog().message)
    }

    @Test
    fun confirmedDeleteAccountFailureIsTracked() {
        mockStatic(NetworkUtils::class.java).use { network ->
            mockStatic(AccountNetworkUtils::class.java).use { accountNetwork ->
                network.`when`<Boolean> { NetworkUtils.isNetworkAvailable(any()) }.thenReturn(true)
                launch()

                click("pref_key_delete_account")
                SettingsRobot.latestDialog().tap(DialogButton.POSITIVE)
                idle()

                val handler = argumentCaptor<DeleteAccountRequestHandler>()
                accountNetwork.verify {
                    AccountNetworkUtils.makeDeleteAccountRequest(eq(EMAIL), eq(TOKEN), handler.capture())
                }

                handler.firstValue.onFailure()
                idle()
            }
        }
        analytics.verify {
            AnalyticsTracker.track(
                Stat.USER_ACCOUNT_DELETE_REQUESTED,
                AnalyticsTracker.CATEGORY_USER,
                "delete_account_request_failure",
            )
        }
    }

    @Test
    fun confirmedDeleteAccountOfflineShowsRetryAndCancelAndRetriesRequest() {
        mockStatic(NetworkUtils::class.java).use { network ->
            mockStatic(AccountNetworkUtils::class.java).use { accountNetwork ->
                network.`when`<Boolean> { NetworkUtils.isNetworkAvailable(any()) }.thenReturn(false)
                launch()

                click("pref_key_delete_account")
                idle()
                SettingsRobot.latestDialog().tap(DialogButton.POSITIVE)
                idle()

                accountNetwork.verify({ AccountNetworkUtils.makeDeleteAccountRequest(any(), any(), any()) }, never())
                val offlineDialog = SettingsRobot.latestDialog()
                assertEquals(activity.getString(R.string.simperium_dialog_message_network), offlineDialog.message)
                assertEquals(activity.getString(R.string.retry), offlineDialog.label(DialogButton.POSITIVE))
                assertEquals(activity.getString(R.string.cancel), offlineDialog.label(DialogButton.NEGATIVE))

                // Reconnect and tap Retry: request is submitted without restarting the flow.
                network.`when`<Boolean> { NetworkUtils.isNetworkAvailable(any()) }.thenReturn(true)
                offlineDialog.tap(DialogButton.POSITIVE)
                idle()

                val handler = argumentCaptor<DeleteAccountRequestHandler>()
                accountNetwork.verify {
                    AccountNetworkUtils.makeDeleteAccountRequest(eq(EMAIL), eq(TOKEN), handler.capture())
                }
                assertTrue(
                    activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG)
                        is SimplenoteProgressDialogFragment
                )

                handler.firstValue.onSuccess()
                idle()
                assertNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
                assertEquals(
                    activity.getString(R.string.account_deletion_message, EMAIL),
                    SettingsRobot.latestDialog().message,
                )
            }
        }
    }

    @Test
    fun confirmedDeleteAccountErrorOffersRetryAndCancel() {
        mockStatic(NetworkUtils::class.java).use { network ->
            mockStatic(AccountNetworkUtils::class.java).use { accountNetwork ->
                network.`when`<Boolean> { NetworkUtils.isNetworkAvailable(any()) }.thenReturn(true)
                launch()

                click("pref_key_delete_account")
                idle()
                SettingsRobot.latestDialog().tap(DialogButton.POSITIVE)
                idle()

                val handler = argumentCaptor<DeleteAccountRequestHandler>()
                accountNetwork.verify {
                    AccountNetworkUtils.makeDeleteAccountRequest(eq(EMAIL), eq(TOKEN), handler.capture())
                }

                handler.firstValue.onFailure()
                idle()

                val errorDialog = SettingsRobot.latestDialog()
                assertEquals(activity.getString(R.string.retry), errorDialog.label(DialogButton.POSITIVE))
                assertEquals(activity.getString(R.string.cancel), errorDialog.label(DialogButton.NEGATIVE))

                // Tap Retry -> resubmits request.
                errorDialog.tap(DialogButton.POSITIVE)
                idle()

                accountNetwork.verify(
                    { AccountNetworkUtils.makeDeleteAccountRequest(eq(EMAIL), eq(TOKEN), handler.capture()) },
                    times(2),
                )

                // Fail again and tap Cancel -> returns to Idle with no dialog showing.
                handler.lastValue.onFailure()
                idle()
                val secondErrorDialog = SettingsRobot.latestDialog()
                secondErrorDialog.tap(DialogButton.NEGATIVE)
                idle()
                assertFalse(secondErrorDialog.isShowing)
            }
        }
    }

    @Test
    fun configChangeDuringDeleteAccountRequestDismissesProgressAndShowsOutcomeAfterRecreation() {
        mockStatic(NetworkUtils::class.java).use { network ->
            mockStatic(AccountNetworkUtils::class.java).use { accountNetwork ->
                network.`when`<Boolean> { NetworkUtils.isNetworkAvailable(any()) }.thenReturn(true)
                launch()

                click("pref_key_delete_account")
                idle()
                SettingsRobot.latestDialog().tap(DialogButton.POSITIVE)
                idle()

                val handler = argumentCaptor<DeleteAccountRequestHandler>()
                accountNetwork.verify {
                    AccountNetworkUtils.makeDeleteAccountRequest(eq(EMAIL), eq(TOKEN), handler.capture())
                }

                // Recreate activity while the delete request is still in flight.
                settings.recreate()

                val recreatedProgress = activity.supportFragmentManager
                    .findFragmentByTag(SimplenoteProgressDialogFragment.TAG) as? SimplenoteProgressDialogFragment
                assertTrue(recreatedProgress != null && recreatedProgress.dialog?.isShowing == true)

                // Callback completes after recreation -> progress dialog dismisses and confirmation dialog appears.
                handler.firstValue.onSuccess()
                idle()
                activity.supportFragmentManager.executePendingTransactions()

                assertNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
                assertEquals(
                    activity.getString(R.string.account_deletion_message, EMAIL),
                    SettingsRobot.latestDialog().message,
                )
            }
        }
    }

    @Test
    fun configChangeDuringDeleteAccountRequestShowsErrorDialogWithRetryAfterFailure() {
        mockStatic(NetworkUtils::class.java).use { network ->
            mockStatic(AccountNetworkUtils::class.java).use { accountNetwork ->
                network.`when`<Boolean> { NetworkUtils.isNetworkAvailable(any()) }.thenReturn(true)
                launch()

                click("pref_key_delete_account")
                idle()
                SettingsRobot.latestDialog().tap(DialogButton.POSITIVE)
                idle()

                val handler = argumentCaptor<DeleteAccountRequestHandler>()
                accountNetwork.verify {
                    AccountNetworkUtils.makeDeleteAccountRequest(eq(EMAIL), eq(TOKEN), handler.capture())
                }

                settings.recreate()

                handler.firstValue.onFailure()
                idle()
                activity.supportFragmentManager.executePendingTransactions()

                assertNull(activity.supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
                val errorDialog = SettingsRobot.latestDialog()
                assertEquals(activity.getString(R.string.retry), errorDialog.label(DialogButton.POSITIVE))
                assertEquals(activity.getString(R.string.cancel), errorDialog.label(DialogButton.NEGATIVE))
            }
        }
    }

    @Test
    fun helpAndWebsiteOpenTheirPages() {
        mockStatic(BrowserUtils::class.java).use { browser ->
            launch()

            assertTrue(click("pref_key_help"))
            assertTrue(click("pref_key_website"))

            browser.verify { BrowserUtils.launchBrowserOrShowError(any(), eq("https://simplenote.com/help")) }
            browser.verify { BrowserUtils.launchBrowserOrShowError(any(), eq("http://simplenote.com")) }
        }
    }

    @Test
    fun browserFailureToastsThatNoBrowserIsAvailable() {
        mockStatic(BrowserUtils::class.java).use { browser ->
            browser.`when`<Unit> { BrowserUtils.launchBrowserOrShowError(any(), any()) }
                .thenThrow(IllegalStateException("no browser"))
            launch()

            assertTrue(click("pref_key_help"))
            assertEquals(activity.getString(R.string.no_browser_available), ShadowToast.getTextOfLatestToast())

            ShadowToast.reset()
            assertTrue(click("pref_key_website"))
            assertEquals(activity.getString(R.string.no_browser_available), ShadowToast.getTextOfLatestToast())
        }
    }

    @Test
    fun aboutOpensTheAboutScreen() {
        launch()

        assertTrue(click("pref_key_about"))

        assertEquals(
            ComponentName(activity, AboutActivity::class.java),
            shadowOf(activity).nextStartedActivity.component,
        )
    }

    @Test
    fun styleOpensTheStylePicker() {
        launch()

        assertTrue(click("pref_key_style"))

        assertEquals(
            ComponentName(activity, StyleActivity::class.java),
            shadowOf(activity).nextStartedActivity.component,
        )
    }

    @Test
    fun logsShareTheAppLogAsPlainText() {
        launch()

        assertTrue(click("pref_key_logs"))

        val chooser = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val share = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, share.action)
        assertEquals("text/plain", share.type)
    }

    @Test
    fun importOpensAJsonOrTextDocumentAndTracks() {
        launch()

        assertTrue(click("pref_key_import"))

        val intent = shadowOf(activity).nextStartedActivityForResult.intent
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertEquals(setOf(Intent.CATEGORY_OPENABLE), intent.categories)
        assertEquals("*/*", intent.type)
        assertArrayEquals(arrayOf("text/*", "application/json"), intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        analytics.verify {
            AnalyticsTracker.track(
                Stat.SETTINGS_IMPORT_NOTES,
                AnalyticsTracker.CATEGORY_NOTE,
                "preferences_import_data_button",
            )
        }
    }

    @Test
    fun exportCreatesANamedJsonDocument() {
        launch()

        assertTrue(click("pref_key_export"))

        assertCreatesExportDocument(shadowOf(activity).nextStartedActivityForResult.intent)
    }

    @Test
    fun themeChangeIsTracked() {
        launch()

        assertTrue(settings.choose(PrefUtils.PREF_THEME, "1"))

        analytics.verify {
            AnalyticsTracker.track(Stat.SETTINGS_THEME_UPDATED, AnalyticsTracker.CATEGORY_USER, "theme_preference")
        }
    }

    @Test
    fun sortOrderChangeUpdatesTheSummaryAndTracksTheNewOrder() {
        launch()
        settings.preset(PrefUtils.PREF_SORT_ORDER, PrefUtils.DATE_MODIFIED_DESCENDING.toString())

        assertTrue(settings.choose(PrefUtils.PREF_SORT_ORDER, PrefUtils.ALPHABETICAL_ASCENDING.toString()))

        assertEquals(
            settings.choiceLabel(PrefUtils.PREF_SORT_ORDER, PrefUtils.ALPHABETICAL_ASCENDING),
            settings.summary(PrefUtils.PREF_SORT_ORDER),
        )
        analytics.verify {
            AnalyticsTracker.track(
                Stat.SETTINGS_SEARCH_SORT_MODE,
                AnalyticsTracker.CATEGORY_SETTING,
                PrefUtils.ALPHABETICAL_ASCENDING_LABEL,
            )
        }
    }

    @Test
    fun everySortOrderTracksItsLabel() {
        launch()
        val labels = mapOf(
            PrefUtils.ALPHABETICAL_ASCENDING to PrefUtils.ALPHABETICAL_ASCENDING_LABEL,
            PrefUtils.ALPHABETICAL_DESCENDING to PrefUtils.ALPHABETICAL_DESCENDING_LABEL,
            PrefUtils.DATE_CREATED_ASCENDING to PrefUtils.DATE_CREATED_ASCENDING_LABEL,
            PrefUtils.DATE_CREATED_DESCENDING to PrefUtils.DATE_CREATED_DESCENDING_LABEL,
            PrefUtils.DATE_MODIFIED_ASCENDING to PrefUtils.DATE_MODIFIED_ASCENDING_LABEL,
            PrefUtils.DATE_MODIFIED_DESCENDING to PrefUtils.DATE_MODIFIED_DESCENDING_LABEL,
        )

        labels.forEach { (index, label) ->
            settings.preset(PrefUtils.PREF_SORT_ORDER, if (index == 0) "1" else "0")
            settings.choose(PrefUtils.PREF_SORT_ORDER, index.toString())

            analytics.verify {
                AnalyticsTracker.track(Stat.SETTINGS_SEARCH_SORT_MODE, AnalyticsTracker.CATEGORY_SETTING, label)
            }
        }
    }

    @Test
    fun unchangedSortOrderIsNotTracked() {
        launch()
        settings.preset(PrefUtils.PREF_SORT_ORDER, PrefUtils.DATE_CREATED_ASCENDING.toString())

        assertTrue(settings.choose(PrefUtils.PREF_SORT_ORDER, PrefUtils.DATE_CREATED_ASCENDING.toString()))

        assertEquals(
            settings.choiceLabel(PrefUtils.PREF_SORT_ORDER, PrefUtils.DATE_CREATED_ASCENDING),
            settings.summary(PrefUtils.PREF_SORT_ORDER),
        )
        analytics.verify(
            { AnalyticsTracker.track(eq(Stat.SETTINGS_SEARCH_SORT_MODE), any(), any()) },
            never(),
        )
    }

    // The editor shares this default: see NoteEditorFragmentDetectLinksTest.
    @Test
    fun detectLinksStartsOnAndIsStoredWhenSettingsOpens() {
        val stored = PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
        assertFalse(stored.contains(PrefUtils.PREF_DETECT_LINKS))

        launch()

        assertTrue(settings.isChecked(PrefUtils.PREF_DETECT_LINKS))
        assertTrue(stored.getBoolean(PrefUtils.PREF_DETECT_LINKS, false))
    }

    // The listener reads the switch before the change lands, so it tracks when a checked switch is turned off.
    @Test
    fun condensedListTracksOnlyWhileTheSwitchIsChecked() {
        launch()
        settings.preset("pref_key_condensed_note_list", false)
        assertTrue(settings.choose("pref_key_condensed_note_list", true))
        analytics.verify(
            { AnalyticsTracker.track(eq(Stat.SETTINGS_LIST_CONDENSED_ENABLED), any(), any()) },
            never(),
        )

        settings.preset("pref_key_condensed_note_list", true)
        assertTrue(settings.choose("pref_key_condensed_note_list", false))
        analytics.verify {
            AnalyticsTracker.track(
                Stat.SETTINGS_LIST_CONDENSED_ENABLED,
                AnalyticsTracker.CATEGORY_USER,
                "condensed_list_preference",
            )
        }
    }

    // Behaviour the Compose settings screen has to keep

    @Test
    fun firstOpenSavesTheXmlDefaults() {
        val stored = PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
        // ScreenshotHarness.applyStyle stores a theme; drop it so this is a first open for every key.
        stored.edit().remove(PrefUtils.PREF_THEME).commit()
        val keys = listOf(PrefUtils.PREF_DETECT_LINKS, PrefUtils.PREF_THEME, FONT_SIZE_KEY, PrefUtils.PREF_SORT_ORDER)
        keys.forEach { assertFalse(it, stored.contains(it)) }

        launch()

        assertTrue(stored.getBoolean(PrefUtils.PREF_DETECT_LINKS, false))
        assertEquals("2", stored.getString(PrefUtils.PREF_THEME, null))
        assertEquals("16", stored.getString(FONT_SIZE_KEY, null))
        assertEquals("0", stored.getString(PrefUtils.PREF_SORT_ORDER, null))
    }

    @Test
    fun firstOpenKeepsValuesAlreadyStored() {
        val stored = PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
        stored.edit()
            .putBoolean(PrefUtils.PREF_DETECT_LINKS, false)
            .putString(FONT_SIZE_KEY, "20")
            .putString(PrefUtils.PREF_SORT_ORDER, PrefUtils.ALPHABETICAL_ASCENDING.toString())
            .commit()

        launch()

        assertFalse(stored.getBoolean(PrefUtils.PREF_DETECT_LINKS, true))
        assertEquals("20", stored.getString(FONT_SIZE_KEY, null))
        assertEquals(PrefUtils.ALPHABETICAL_ASCENDING.toString(), stored.getString(PrefUtils.PREF_SORT_ORDER, null))
    }

    @Test
    fun fontDetectLinksAndSortTagsChangesSendNoAnalytics() {
        launch()

        assertTrue(settings.choose(FONT_SIZE_KEY, "22"))
        assertTrue(settings.choose(PrefUtils.PREF_DETECT_LINKS, false))
        assertTrue(settings.choose(PrefUtils.PREF_SORT_TAGS_ALPHA, true))
        idle()

        val stored = PreferenceManager.getDefaultSharedPreferences(activity)
        assertEquals("22", stored.getString(FONT_SIZE_KEY, null))
        assertFalse(stored.getBoolean(PrefUtils.PREF_DETECT_LINKS, true))
        assertTrue(stored.getBoolean(PrefUtils.PREF_SORT_TAGS_ALPHA, false))
        analytics.verify({ AnalyticsTracker.track(any(), anyOrNull(), anyOrNull()) }, never())
        analytics.verify({ AnalyticsTracker.track(any(), anyOrNull(), anyOrNull(), anyOrNull()) }, never())
        analytics.verify({ AnalyticsTracker.track(any()) }, never())
        analytics.verify({ AnalyticsTracker.track(any(), anyOrNull<Map<String, *>>()) }, never())
    }

    // The link in the summary is not what opens the page: the preference's XML intent opens it from anywhere on the
    // row, and the fragment sets no click listener of its own.
    @Test
    fun theWholeCookieRowOpensTheCookiePolicy() {
        launch()
        assertFalse(settings.hasOwnClickAction("pref_key_analytics_enabled_summary"))

        settings.tapWholeRow("pref_key_analytics_enabled_summary")

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(Uri.parse("https://automattic.com/cookies"), started.data)
    }

    @Test
    fun authorizedStatusLeavesTheAccountEmailSummaryAsItWas() {
        user.stub { on { email } doReturn null }
        launch(needsAuthorization = true)
        assertNull(settings.summary("pref_key_authenticate"))

        user.stub { on { email } doReturn EMAIL }
        settings.userStatusListener.onUserStatusChange(User.Status.AUTHORIZED)
        idle()

        assertEquals(activity.getString(R.string.log_out), settings.title("pref_key_authenticate"))
        assertNull(settings.summary("pref_key_authenticate"))
    }

    // NotesActivity registers both listeners in onCreate only. Settings replaces them and never clears or hands them
    // back, so Simperium keeps calling Settings after it closes.
    @Test
    fun simperiumListenersStayWithSettingsAfterItCloses() {
        launch()

        controller.pause().stop().destroy()

        verify(simperium).setUserStatusChangeListener(isNotNull())
        verify(simperium).setOnUserCreatedListener(isNotNull())
        verify(simperium, times(1)).setUserStatusChangeListener(anyOrNull())
        verify(simperium, times(1)).setOnUserCreatedListener(anyOrNull())
    }

    // Document results

    @Test
    fun importResultImportsTheChosenFile() {
        val note = mock<Note> { on { tags } doReturn arrayListOf() }
        // FileUtils.readFile ends every line with a newline.
        whenever(notesRepository.noteForImport("imported note\n")).thenReturn(note)
        launch()

        click("pref_key_import")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, fileUri("notes.txt", "imported note"))
        awaitSnackbar()

        verify(notesRepository).saveImportedNote(note)
        assertEquals(
            activity.resources.getQuantityString(R.plurals.import_message_success_count, 1, 1),
            settings.snackbarText(),
        )
    }

    @Test
    fun aMessageThatWaitsForAnotherOneIsStillShownAfterACollection() {
        launch()
        val fragment = activity.supportFragmentManager.fragments.filterIsInstance<PreferencesFragment>().single()
        showTransferMessage(fragment, "first")
        idle()
        assertEquals("first", settings.snackbarText())

        showTransferMessage(fragment, "second")
        // Messages in the main thread's queue hold it at first, and nothing does while the first one slides away.
        val looper = shadowOf(Looper.getMainLooper())
        while (!looper.isIdle) {
            looper.runOneTask()
            collectGarbage()
        }

        assertEquals("second", settings.snackbarText())
    }

    @Test
    fun importResultReportsEachImportFailure() {
        launch()
        val failures = listOf(
            fileUri("notes.pdf", "binary") to R.string.import_unknown,
            fileUri("notes.json", "not json") to R.string.import_error_parse,
            documentUri("missing.txt") to R.string.import_error_file,
        )

        failures.forEach { (uri, message) ->
            click("pref_key_import")
            deliver(shadowOf(activity).nextStartedActivityForResult.intent, uri)
            awaitSnackbar(expectedText = activity.getString(message))

            assertEquals(activity.getString(message), settings.snackbarText())
            assertEquals(activity.getString(R.string.try_again), settings.snackbarActionText())
        }
        verify(notesRepository, never()).saveImportedNote(any())
    }

    @Test
    fun importFailureSnackbarTryAgainRelaunchesPicker() {
        launch()

        click("pref_key_import")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, fileUri("notes.pdf", "binary"))
        awaitSnackbar(expectedText = activity.getString(R.string.import_unknown))

        settings.tapSnackbarAction()

        val retryIntent = shadowOf(activity).nextStartedActivityForResult.intent
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, retryIntent.action)
    }

    @Test
    fun importResultLargeJsonExportRunsOffMainThread() {
        val noteCount = 1_000
        val tagsPerNote = listOf("tag1", "tag2", "tag3", "tag4", "tag5")
        val activeNotes = JSONArray()
        repeat(noteCount) { index ->
            activeNotes.put(
                JSONObject()
                    .put("content", "Note $index")
                    .put("tags", JSONArray(tagsPerNote))
            )
        }
        val exportJson = JSONObject().put("activeNotes", activeNotes).toString()
        val uri = fileUri("large-export.json", exportJson)

        val mainThread = Thread.currentThread()
        val saveThreads = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val mockNote = mock<Note> { on { tags } doReturn ArrayList(tagsPerNote) }
        whenever(notesRepository.noteForImport(any<JSONObject>())).thenReturn(mockNote)
        whenever(tagsRepository.saveTag(any())).thenReturn(true)
        notesRepository.stub {
            on { saveImportedNote(any()) }.thenAnswer {
                saveThreads.add(Thread.currentThread())
            }
        }
        launch()

        click("pref_key_import")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, uri)
        awaitSnackbar()

        assertEquals(
            activity.resources.getQuantityString(R.plurals.import_message_success_count, noteCount, noteCount),
            settings.snackbarText(),
        )
        assertEquals(noteCount, saveThreads.size)
        assertTrue(
            "Expected all saveImportedNote calls off main thread ($mainThread), saw: ${saveThreads.toSet()}",
            saveThreads.none { it == mainThread },
        )
    }

    @Test
    fun logOutIsBlockedWhileAnImportStartedBeforeSettingsWasReopenedRuns() {
        val blocked = blockedImport()
        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doReturn false }
        mockStatic(AuthUtils::class.java).use { authUtils ->
            try {
                startImportThenReopenSettings(blocked)

                assertTrue(click("pref_key_authenticate"))
                idle()

                authUtils.verify({ AuthUtils.logOut(any(), any()) }, never())
                assertFalse(activity.isFinishing)
                assertEquals(
                    activity.getString(R.string.import_in_progress_log_out),
                    ShadowToast.getTextOfLatestToast(),
                )
            } finally {
                finishImport(blocked)
            }

            // Once the import has ended, logging out works again.
            assertTrue(click("pref_key_authenticate"))
            idle()
            authUtils.verify { AuthUtils.logOut(any(), any()) }
        }
    }

    @Test
    fun logOutIsBlockedWhileAnExportIsStillReading() {
        val read = CompletableDeferred<Unit>()
        notesRepository.stub {
            onBlocking { hasUnsyncedNotes() } doReturn false
            onBlocking { allNotesForExport() } doSuspendableAnswer {
                read.await()
                emptyList()
            }
        }
        mockStatic(AuthUtils::class.java).use { authUtils ->
            launch()
            click("pref_key_export")
            deliver(shadowOf(activity).nextStartedActivityForResult.intent, Uri.fromFile(tempFolder.newFile()))
            try {
                assertTrue(click("pref_key_authenticate"))
                idle()

                authUtils.verify({ AuthUtils.logOut(any(), any()) }, never())
                assertFalse(activity.isFinishing)
                assertEquals(
                    activity.getString(R.string.export_in_progress_log_out),
                    ShadowToast.getTextOfLatestToast(),
                )
            } finally {
                read.complete(Unit)
                awaitExports()
            }

            assertTrue(click("pref_key_authenticate"))
            idle()
            authUtils.verify { AuthUtils.logOut(any(), any()) }
        }
    }

    private fun awaitExports() {
        repeat(500) {
            idle()
            if (!PreferencesStreams.isExportRunning) return
            Thread.sleep(10)
        }
        assertFalse(PreferencesStreams.isExportRunning)
    }

    // Not for the message: a transfer that ends before Settings is resumed again reports it as a Toast.
    private fun awaitTransfers() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SNACKBAR_TIMEOUT_SECONDS)
        while (PreferencesStreams.isImportRunning || PreferencesStreams.isExportRunning) {
            assertTrue("The transfer did not end", System.nanoTime() < deadline)
            idle()
            Thread.sleep(10)
        }
        idle()
    }

    @Test
    fun theImportResultIsLoggedWhenSettingsClosedBeforeTheImportEnded() {
        val blocked = blockedImport()
        launch()
        click("pref_key_import")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, fileUri("notes.txt", "imported note"))
        assertTrue(blocked.saving.await(IMPORT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        controller.pause().stop().destroy()
        AppLog.clearForTesting()

        finishImport(blocked)

        assertTrue(AppLog.get(), AppLog.get().contains("Notes imported correctly!"))
    }

    @Test
    fun theImportMessageShowsWhenSettingsClosedBeforeTheImportEnded() {
        val blocked = blockedImport()
        launch()
        click("pref_key_import")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, fileUri("notes.txt", "imported note"))
        assertTrue(blocked.saving.await(IMPORT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        controller.pause().stop().destroy()

        finishImport(blocked)

        assertEquals(
            activity.resources.getQuantityString(R.plurals.import_message_success_count, 1, 1),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun theExportMessageShowsWhenSettingsClosedBeforeTheExportEnded() {
        val read = CompletableDeferred<Unit>()
        notesRepository.stub {
            onBlocking { allNotesForExport() } doSuspendableAnswer {
                read.await()
                emptyList()
            }
        }
        launch()
        click("pref_key_export")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, Uri.fromFile(tempFolder.newFile()))
        controller.pause().stop().destroy()

        read.complete(Unit)
        awaitToast()

        assertEquals(
            activity.resources.getQuantityString(R.plurals.export_message_success_count, 0, 0),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    @Config(sdk = [32])
    fun beforeAndroid13TheImportMessageIsInTheAppLanguageAfterSettingsClosed() {
        val blocked = BlockedImport()
        val note = mock<Note> { on { tags } doReturn arrayListOf() }
        whenever(notesRepository.noteForImport("imported note\n")).thenReturn(note)
        notesRepository.stub {
            on { saveImportedNote(any()) }.thenAnswer {
                blocked.awaitRelease()
                throw IllegalStateException("disk full")
            }
        }
        launch()
        click("pref_key_import")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, fileUri("notes.txt", "imported note"))
        assertTrue(blocked.saving.await(IMPORT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        controller.pause().stop().destroy()
        chooseAppLanguage("fr")

        finishImport(blocked)

        assertEquals(french(R.string.import_error_file), ShadowToast.getTextOfLatestToast())
    }

    @Test
    @Config(sdk = [32])
    fun beforeAndroid13TheExportMessageIsInTheAppLanguageAfterSettingsClosed() {
        val read = CompletableDeferred<Unit>()
        notesRepository.stub {
            onBlocking { allNotesForExport() } doSuspendableAnswer {
                read.await()
                throw IllegalStateException("bucket")
            }
        }
        launch()
        click("pref_key_export")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, Uri.fromFile(tempFolder.newFile()))
        controller.pause().stop().destroy()
        chooseAppLanguage("fr")

        read.complete(Unit)
        awaitToast()

        assertEquals(french(R.string.export_message_failure), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aSecondImportIsBlockedWhileTheFirstRunsAfterSettingsWasReopened() {
        val blocked = blockedImport()
        try {
            startImportThenReopenSettings(blocked)

            assertTrue(click("pref_key_import"))
            idle()

            assertNull(shadowOf(activity).peekNextStartedActivityForResult())
            assertEquals(activity.getString(R.string.import_in_progress), ShadowToast.getTextOfLatestToast())
        } finally {
            finishImport(blocked)
        }
    }

    @Test
    fun exportResultWritesEveryNote() {
        val active = note("a", "Alpha", tags = listOf("b", "A"), pinned = true, markdown = true, url = "https://x")
        val trashed = note("t", "Trashed", deleted = true)
        notesRepository.stub { onBlocking { allNotesForExport() } doReturn listOf(active, trashed) }
        val file = tempFolder.newFile("export.json")
        launch()

        click("pref_key_export")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, Uri.fromFile(file))
        awaitSnackbar()

        assertEquals(
            activity.resources.getQuantityString(R.plurals.export_message_success_count, 2, 2),
            settings.snackbarText(),
        )
        val export = JSONObject(file.readText())
        val activeJson = export.getJSONArray("activeNotes").getJSONObject(0)
        assertEquals(1, export.getJSONArray("activeNotes").length())
        assertEquals("a", activeJson.getString("id"))
        assertEquals("Alpha", activeJson.getString("content"))
        assertEquals("created-a", activeJson.getString("creationDate"))
        assertEquals("modified-a", activeJson.getString("lastModified"))
        assertTrue(activeJson.getBoolean("pinned"))
        assertTrue(activeJson.getBoolean("markdown"))
        assertEquals("[\"A\",\"b\"]", activeJson.getJSONArray("tags").toString())
        assertEquals("https://x", activeJson.getString("publicURL"))
        val trashedJson = export.getJSONArray("trashedNotes").getJSONObject(0)
        assertEquals("t", trashedJson.getString("id"))
        assertEquals(
            setOf("id", "content", "creationDate", "lastModified"),
            trashedJson.keys().asSequence().toSet(),
        )
    }

    @Test
    fun exportFailureShowsSnackbarWithTryAgain() {
        notesRepository.stub { onBlocking { allNotesForExport() } doThrow IllegalStateException("bucket") }
        launch()

        click("pref_key_export")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, Uri.fromFile(tempFolder.newFile("x.json")))
        awaitSnackbar()

        assertEquals(activity.getString(R.string.export_message_failure), settings.snackbarText())
        assertEquals(activity.getString(R.string.try_again), settings.snackbarActionText())
    }

    @Test
    fun unsyncedExportResultWritesOnlyNewAndModifiedNotes() {
        val notes = listOf(
            note("new", "New", isNew = true),
            note("modified", "Modified", modified = true),
            note("synced", "Synced"),
        )
        notesRepository.stub {
            onBlocking { hasUnsyncedNotes() } doReturn true
            onBlocking { allNotesForExport() } doReturn notes
        }
        val file = tempFolder.newFile("unsynced.json")
        launch(needsAuthorization = false)

        click("pref_key_authenticate")
        idle()
        SettingsRobot.latestDialog().tap(DialogButton.NEUTRAL)
        idle()
        val request = shadowOf(activity).nextStartedActivityForResult.intent
        assertCreatesExportDocument(request)
        deliver(request, Uri.fromFile(file))
        awaitSnackbar()

        assertEquals(
            activity.resources.getQuantityString(R.plurals.export_message_success_count, 2, 2),
            settings.snackbarText(),
        )
        val activeNotes = JSONObject(file.readText()).getJSONArray("activeNotes")
        val ids = (0 until activeNotes.length()).map { activeNotes.getJSONObject(it).getString("id") }
        assertEquals(listOf("new", "modified"), ids)
        assertFalse(activity.isFinishing)
    }

    @Test
    fun canceledOrEmptyResultsDoNothing() {
        launch()

        click("pref_key_export")
        shadowOf(activity).receiveResult(
            shadowOf(activity).nextStartedActivityForResult.intent,
            Activity.RESULT_CANCELED,
            Intent().setData(Uri.fromFile(tempFolder.newFile("canceled.json"))),
        )
        click("pref_key_import")
        val importRequest = shadowOf(activity).nextStartedActivityForResult.intent
        shadowOf(activity).receiveResult(importRequest, Activity.RESULT_OK, null)
        idle()

        assertNull(ShadowToast.getLatestToast())
        assertNull(settings.snackbarText())
        verify(notesRepository, never()).noteForImport(any<String>())
    }

    @Test
    fun importResultWithoutAUriShowsImportFailureAndNeverExportFailure() {
        launch()

        click("pref_key_import")
        val request = shadowOf(activity).nextStartedActivityForResult.intent
        shadowOf(activity).receiveResult(request, Activity.RESULT_OK, Intent())
        idle()

        assertEquals(activity.getString(R.string.import_error_file), settings.snackbarText())
        assertNotEquals(activity.getString(R.string.export_message_failure), settings.snackbarText())
        assertEquals(activity.getString(R.string.try_again), settings.snackbarActionText())
    }

    @Test
    fun exportResultWithoutAUriShowsExportFailure() {
        launch()

        click("pref_key_export")
        val request = shadowOf(activity).nextStartedActivityForResult.intent
        shadowOf(activity).receiveResult(request, Activity.RESULT_OK, Intent())
        idle()

        assertEquals(activity.getString(R.string.export_message_failure), settings.snackbarText())
        assertEquals(activity.getString(R.string.try_again), settings.snackbarActionText())
    }

    @Test
    fun importAndExportRowsShowFormatSummariesAtRestAndInlineProgressWhileRunning() {
        val blocked = blockedImport()
        launch()

        assertEquals(activity.getString(R.string.import_setting_summary), settings.summary("pref_key_import"))
        assertEquals(activity.getString(R.string.export_setting_summary), settings.summary("pref_key_export"))
        assertTrue(settings.isEnabled("pref_key_import"))
        assertTrue(settings.isEnabled("pref_key_export"))
        assertFalse(settings.isBusy("pref_key_import"))
        assertFalse(settings.isBusy("pref_key_export"))

        try {
            click("pref_key_import")
            deliver(shadowOf(activity).nextStartedActivityForResult.intent, fileUri("notes.txt", "imported note"))
            assertTrue(blocked.saving.await(IMPORT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            idle()

            assertFalse(settings.isEnabled("pref_key_import"))
            assertEquals(activity.getString(R.string.import_in_progress_summary), settings.summary("pref_key_import"))
            assertTrue(settings.isBusy("pref_key_import"))

            // Reopening Settings while import is running preserves the inline progress state.
            controller.pause().stop().destroy()
            launch()
            assertFalse(settings.isEnabled("pref_key_import"))
            assertEquals(activity.getString(R.string.import_in_progress_summary), settings.summary("pref_key_import"))
            assertTrue(settings.isBusy("pref_key_import"))
        } finally {
            finishImport(blocked)
        }

        assertTrue(settings.isEnabled("pref_key_import"))
        assertEquals(activity.getString(R.string.import_setting_summary), settings.summary("pref_key_import"))
        assertFalse(settings.isBusy("pref_key_import"))
    }

    @Test
    fun exportRowShowsInlineProgressWhileRunningAndRestoresSummaryAfterCompletion() {
        val read = CompletableDeferred<Unit>()
        notesRepository.stub {
            onBlocking { allNotesForExport() } doSuspendableAnswer {
                read.await()
                listOf(note("a", "Alpha"))
            }
        }
        launch()

        click("pref_key_export")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, Uri.fromFile(tempFolder.newFile("out.json")))
        try {
            assertFalse(settings.isEnabled("pref_key_export"))
            assertEquals(activity.getString(R.string.export_in_progress_summary), settings.summary("pref_key_export"))
            assertTrue(settings.isBusy("pref_key_export"))
        } finally {
            read.complete(Unit)
            awaitExports()
        }

        assertTrue(settings.isEnabled("pref_key_export"))
        assertEquals(activity.getString(R.string.export_setting_summary), settings.summary("pref_key_export"))
        assertFalse(settings.isBusy("pref_key_export"))
    }

    @Test
    fun aStoppedScreenGetsTheImportMessageAsAToast() {
        val blocked = blockedImport()
        launch()
        click("pref_key_import")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, fileUri("notes.txt", "imported note"))
        assertTrue(blocked.saving.await(IMPORT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        controller.pause().stop()

        finishImport(blocked)

        assertEquals(importedOneNote(), ShadowToast.getTextOfLatestToast())
        assertNull(settings.snackbarText())
    }

    // The message belongs to the screen that started the import, not to the one that replaced it.
    @Test
    fun aRecreatedScreenGetsTheImportMessageAsAToast() {
        val blocked = blockedImport()
        launch()
        click("pref_key_import")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, fileUri("notes.txt", "imported note"))
        assertTrue(blocked.saving.await(IMPORT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        settings.recreate()

        finishImport(blocked)

        assertEquals(importedOneNote(), ShadowToast.getTextOfLatestToast())
        assertNull(settings.snackbarText())
    }

    @Test
    fun tryAgainAfterAFailedExportOpensAPickerThatExportsEveryNote() {
        val notes = listOf(note("new", "New", isNew = true), note("synced", "Synced"))
        failTheFirstExport(notes)
        launch()
        click("pref_key_export")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, Uri.fromFile(tempFolder.newFile()))
        awaitSnackbar(expectedText = activity.getString(R.string.export_message_failure))

        settings.tapSnackbarAction()

        assertEquals(listOf("new", "synced"), exportedIds())
    }

    @Test
    fun tryAgainAfterAFailedUnsyncedExportKeepsToUnsyncedNotes() {
        val notes = listOf(note("new", "New", isNew = true), note("synced", "Synced"))
        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doReturn true }
        failTheFirstExport(notes)
        launch()
        click("pref_key_authenticate")
        idle()
        SettingsRobot.latestDialog().tap(DialogButton.NEUTRAL)
        idle()
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, Uri.fromFile(tempFolder.newFile()))
        awaitSnackbar(expectedText = activity.getString(R.string.export_message_failure))

        settings.tapSnackbarAction()

        assertEquals(listOf("new"), exportedIds())
    }

    private fun failTheFirstExport(notes: List<Note>) {
        var reads = 0
        notesRepository.stub {
            onBlocking { allNotesForExport() } doSuspendableAnswer {
                check(reads++ > 0) { "bucket" }
                notes
            }
        }
    }

    // Answers the picker that is open, and returns the ids of the notes written to the chosen file.
    private fun exportedIds(): List<String> {
        val request = shadowOf(activity).nextStartedActivityForResult.intent
        assertCreatesExportDocument(request)
        val file = tempFolder.newFile("retried.json")
        deliver(request, Uri.fromFile(file))
        awaitExports()
        val written = JSONObject(file.readText()).getJSONArray("activeNotes")
        return (0 until written.length()).map { written.getJSONObject(it).getString("id") }
    }

    private fun importedOneNote(): String =
        activity.resources.getQuantityString(R.plurals.import_message_success_count, 1, 1)

    // Writes the record AppCompat keeps of the language picked below Android 13. Call it once the screen is gone:
    // Robolectric gives a screen and the application one set of resources, so a screen applying it would translate both.
    private fun chooseAppLanguage(tag: String) =
        AppLocalesStorageHelper.persistLocales(activity.applicationContext, tag)

    private fun french(@StringRes id: Int): String {
        val configuration = Configuration(activity.resources.configuration).apply { setLocale(Locale.FRENCH) }
        val french = activity.createConfigurationContext(configuration).getString(id)
        assertNotEquals("no French translation", activity.getString(id), french)
        return french
    }

    private fun launch(needsAuthorization: Boolean = false) {
        whenever(simperium.needsAuthorization()).thenReturn(needsAuthorization)
        settings.launch()
    }

    // An import whose first saved note waits until finish(), so it is still running while Settings is reopened.
    private class BlockedImport {
        val saving = CountDownLatch(1)
        private val release = CountDownLatch(1)

        fun awaitRelease() {
            saving.countDown()
            release.await(IMPORT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }

        fun finish() {
            release.countDown()
        }
    }

    private fun blockedImport(): BlockedImport {
        val blocked = BlockedImport()
        val note = mock<Note> { on { tags } doReturn arrayListOf() }
        whenever(notesRepository.noteForImport("imported note\n")).thenReturn(note)
        notesRepository.stub {
            on { saveImportedNote(any()) }.thenAnswer { blocked.awaitRelease() }
        }
        return blocked
    }

    private fun startImportThenReopenSettings(blocked: BlockedImport) {
        launch(needsAuthorization = false)
        click("pref_key_import")
        deliver(shadowOf(activity).nextStartedActivityForResult.intent, fileUri("notes.txt", "imported note"))
        assertTrue(blocked.saving.await(IMPORT_TIMEOUT_SECONDS, TimeUnit.SECONDS))

        controller.pause().stop().destroy()
        launch(needsAuthorization = false)
        assertTrue(PreferencesStreams.isImportRunning)
    }

    // The import's job completes on the main looper, which clears isImportRunning for the tests that follow.
    private fun finishImport(blocked: BlockedImport) {
        blocked.finish()
        repeat(500) {
            idle()
            if (!PreferencesStreams.isImportRunning) return
            Thread.sleep(10)
        }
        assertFalse(PreferencesStreams.isImportRunning)
    }

    private fun click(key: String): Boolean = settings.tap(key)

    private fun deliver(request: Intent, uri: Uri) {
        shadowOf(activity).receiveResult(request, Activity.RESULT_OK, Intent().setData(uri))
        idle()
    }

    private fun forgetTheTheme() {
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext()).edit()
            .remove(PrefUtils.PREF_THEME)
            .commit()
    }

    /** Answers the last request the way a picker does: while the screen is stopped, then it comes back. */
    private fun deliverAfterStop(uri: Uri) {
        val request = shadowOf(activity).nextStartedActivityForResult.intent
        controller.pause().stop()
        shadowOf(activity).receiveResult(request, Activity.RESULT_OK, Intent().setData(uri))
        controller.restart()
        assertFalse("Settings was rebuilt and lost the result", activity.isFinishing)
        controller.start().resume()
        idle()
    }

    // Imports resolve their type through the content resolver, so they are served by a content provider.
    private fun fileUri(name: String, content: String): Uri {
        tempFolder.newFile(name).writeText(content)
        return documentUri(name)
    }

    private fun documentUri(name: String): Uri = Uri.parse("content://$DOCUMENTS_AUTHORITY/$name")

    private fun assertCreatesExportDocument(intent: Intent) {
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertEquals(setOf(Intent.CATEGORY_OPENABLE), intent.categories)
        assertEquals("application/json", intent.type)
        assertEquals(activity.getString(R.string.export_file), intent.getStringExtra(Intent.EXTRA_TITLE))
    }

    private fun note(
        key: String,
        content: String,
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
        markdown: Boolean = false,
        url: String = "",
        deleted: Boolean = false,
        isNew: Boolean = false,
        modified: Boolean = false,
    ): Note = mock {
        on { simperiumKey } doReturn key
        on { this.content } doReturn content
        on { creationDateString } doReturn "created-$key"
        on { modificationDateString } doReturn "modified-$key"
        on { isPinned } doReturn pinned
        on { isMarkdownEnabled } doReturn markdown
        on { this.tags } doReturn ArrayList(tags)
        on { publishedUrl } doReturn url
        on { isDeleted } doReturn deleted
        on { this.isNew } doReturn isNew
        on { isModified } doReturn modified
    }

    private fun showTransferMessage(fragment: PreferencesFragment, text: String) {
        ReflectionHelpers.callInstanceMethod<Boolean>(
            fragment,
            "showTransferMessage",
            ReflectionHelpers.ClassParameter.from(
                SettingsTransfers.Message::class.java,
                SettingsTransfers.Message(text),
            ),
        )
    }

    private fun collectGarbage() {
        val collected = WeakReference(Any())
        while (collected.get() != null) {
            System.gc()
            Thread.sleep(10)
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    // The export write runs on Dispatchers.IO and posts its toast back to the main looper.
    private fun awaitToast() {
        repeat(200) {
            idle()
            if (ShadowToast.getLatestToast() != null) return
            Thread.sleep(10)
        }
    }

    // The work behind a snackbar runs on Dispatchers.IO, so a busy machine can take seconds to get to it.
    private fun awaitSnackbar(expectedText: String? = null) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SNACKBAR_TIMEOUT_SECONDS)
        do {
            idle()
            val text = settings.snackbarText()
            if (text != null && (expectedText == null || text == expectedText)) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        fail(
            "No snackbar \"${expectedText.orEmpty()}\". Showing: ${settings.snackbarText()}, " +
                "latest toast: ${ShadowToast.getTextOfLatestToast()}, " +
                "import running: ${PreferencesStreams.isImportRunning}"
        )
    }

    private companion object {
        const val EMAIL = "user@example.com"
        const val TOKEN = "token"
        const val FONT_SIZE_KEY = "pref_key_font_size"
        const val DOCUMENTS_AUTHORITY = "com.automattic.simplenote.test.documents"
        const val IMPORT_TIMEOUT_SECONDS = 5L
        const val SNACKBAR_TIMEOUT_SECONDS = 20L
        val COMPONENT_PACKAGE =
            if (BuildConfig.DEBUG) "com.automattic.simplenote.debug" else "com.automattic.simplenote"
    }
}

class ImportDocumentsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri): String? =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(uri.lastPathSegment!!.substringAfterLast('.'))

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(File(root, uri.lastPathSegment!!), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    companion object {
        lateinit var root: File
    }
}
