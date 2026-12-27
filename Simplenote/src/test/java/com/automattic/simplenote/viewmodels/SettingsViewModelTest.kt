package com.automattic.simplenote.viewmodels

import android.app.Activity
import android.app.Application
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.PreferencesStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Preferences.Companion.PREFERENCES_OBJECT_KEY
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumPreferencesRepository
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SettingsPrefsStore
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.User
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AbstractPasscodeKeyboardActivity
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.FakeBiometricGateway
import org.wordpress.passcodelock.PasscodeBiometricAvailability
import org.wordpress.passcodelock.PasscodeSettingsController.FingerprintRow

/** The parts of [SettingsViewModel] that the screen's own tests cannot see. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SettingsViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val stored = PreferenceManager.getDefaultSharedPreferences(context)
    private val user = mock<User> { on { email } doReturn "user@example.com" }
    private val simperium = mock<Simperium> { on { user } doReturn user }
    private val bucket = mock<Bucket<Preferences>>()
    private val preferences = mock<Preferences>()
    private val notesRepository = mock<NotesRepository>()
    private val store = ViewModelStore()
    private val savedState = SavedStateHandle()
    private lateinit var analytics: MockedStatic<AnalyticsTracker>

    @Before
    fun setUp() {
        stored.edit().clear().commit()
        whenever(bucket.get(PREFERENCES_OBJECT_KEY)).thenReturn(preferences)
        analytics = mockStatic(AnalyticsTracker::class.java)
    }

    @After
    fun tearDown() {
        AppLockManager.getInstance().setCurrentAppLock(null)
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = null
        store.clear()
        analytics.close()
    }

    @Test
    fun anOpenDialogIsKeptForTheNextViewModelUntilItIsDismissed() {
        viewModel().openDialog(SettingsDialog.THEME)
        store.clear()

        val restored = viewModel()
        assertEquals(SettingsDialog.THEME, restored.uiState.value.openDialog)

        restored.dismissDialog()
        store.clear()

        assertNull(viewModel().uiState.value.openDialog)
    }

    @Test
    fun theSyncedChoiceReplacesTheKeptOneOnCreateAndOnRefresh() {
        keep(true)
        whenever(preferences.analyticsEnabled).thenReturn(false)
        val viewModel = viewModel()

        viewModel.onScreenCreated()

        assertFalse(viewModel.uiState.value.analyticsEnabled)
        assertFalse(kept())

        whenever(preferences.analyticsEnabled).thenReturn(true)
        bucketListener().onNetworkChange(bucket, Bucket.ChangeType.MODIFY, PREFERENCES_OBJECT_KEY)
        viewModel.refresh()

        assertTrue(viewModel.uiState.value.analyticsEnabled)
        assertTrue(kept())
        verify(preferences, never()).save()
    }

    @Test
    fun aMissingObjectIsCreatedWithTheKeptOff() {
        keep(false)
        objectIsMissing()
        val created = mock<Preferences>()
        whenever(bucket.newObject(PREFERENCES_OBJECT_KEY)).thenReturn(created)
        val viewModel = viewModel()

        viewModel.onScreenCreated()

        verify(created).analyticsEnabled = false
        verify(created).save()
        assertFalse(viewModel.uiState.value.analyticsEnabled)
        assertFalse(kept())
    }

    @Test
    fun refreshShowsTheKeptChoiceAndCreatesNothingForAMissingObject() {
        objectIsMissing()
        val viewModel = viewModel()
        keep(false)

        viewModel.refresh()

        assertFalse(viewModel.uiState.value.analyticsEnabled)
        verify(bucket, never()).newObject(PREFERENCES_OBJECT_KEY)
    }

    // The save of a choice can still be waiting when Settings resumes
    @Test
    fun resumingDoesNotReadTheStoredObject() {
        whenever(preferences.analyticsEnabled).thenReturn(true)
        val viewModel = viewModel()
        viewModel.onScreenCreated()
        viewModel.onEvent(SettingsEvent.AnalyticsChanged(false))
        clearInvocations(bucket)

        viewModel.refresh()

        assertFalse(viewModel.uiState.value.analyticsEnabled)
        assertFalse(kept())
        verify(bucket, never()).get(PREFERENCES_OBJECT_KEY)
    }

    @Test
    fun anAnalyticsChoiceIsStoredBeforeTheTapReturns() {
        val viewModel = viewModel()

        viewModel.onEvent(SettingsEvent.AnalyticsChanged(false))
        store.clear()

        verify(preferences).analyticsEnabled = false
        verify(preferences).save()
        assertFalse(kept())
    }

    @Test
    fun anObjectWithoutAChoiceLeavesTheKeptOffOnCreateAndRefresh() {
        keep(false)
        whenever(preferences.lacksAnalyticsChoice).thenReturn(true)
        whenever(preferences.analyticsEnabled).thenReturn(true)
        val viewModel = viewModel()

        viewModel.onScreenCreated()

        verify(preferences).analyticsEnabled = false
        assertFalse(viewModel.uiState.value.analyticsEnabled)

        viewModel.refresh()

        assertFalse(viewModel.uiState.value.analyticsEnabled)
        assertFalse(kept())
    }

    @Test
    fun anAnalyticsChoiceWithoutAnObjectIsKeptOnTheDevice() {
        objectIsMissing()
        val viewModel = viewModel()

        viewModel.onEvent(SettingsEvent.AnalyticsChanged(false))

        assertFalse(kept())
        assertFalse(viewModel.uiState.value.analyticsEnabled)
    }

    @Test
    fun everyCreatedScreenTakesTheListenersAgain() {
        val viewModel = viewModel()

        viewModel.onScreenCreated()
        viewModel.onScreenCreated()

        verify(simperium, times(2)).setUserStatusChangeListener(viewModel)
        verify(simperium, times(2)).setOnUserCreatedListener(viewModel)
    }

    @Test
    fun aSignInShowsAndIsTrackedOnlyUntilSettingsCloses() {
        whenever(simperium.needsAuthorization()).thenReturn(true)
        val viewModel = viewModel()

        viewModel.onUserStatusChange(User.Status.AUTHORIZED)
        viewModel.onUserCreated(user)

        assertTrue(viewModel.uiState.value.isSignedIn)
        verifySignInTracked(times = 1)
        verifyAccountCreationTracked(times = 1)

        store.clear()
        viewModel.onUserStatusChange(User.Status.AUTHORIZED)
        viewModel.onUserCreated(user)

        verifySignInTracked(times = 1)
        verifyAccountCreationTracked(times = 1)
    }

    @Test
    fun aCheckAnswersOnceAndARepeatedTapJoinsIt() {
        val answer = pendingCheck()
        val viewModel = viewModel()
        val answers = answersOf(viewModel)

        assertNull(viewModel.requestLogOut())
        assertNull(viewModel.requestLogOut())
        answer.complete(false)
        idle()

        assertEquals(listOf(false), answers)
    }

    @Test
    fun aCancelledCheckNeverAnswersAndTheNextTapAsksAgain() {
        val first = pendingCheck()
        val viewModel = viewModel()
        val answers = answersOf(viewModel)
        viewModel.requestLogOut()

        viewModel.cancelLogOutCheck()
        first.complete(false)
        idle()

        assertEquals(emptyList<Boolean>(), answers)

        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doReturn true }
        viewModel.requestLogOut()
        idle()

        assertEquals(listOf(true), answers)
    }

    @Test
    fun anAnswerNobodyTakesIsNotKept() {
        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doReturn false }
        val viewModel = viewModel()
        viewModel.requestLogOut()
        idle()

        assertEquals(emptyList<Boolean>(), answersOf(viewModel))
    }

    @Test
    fun aCheckThatFailsCountsAsUnsynced() {
        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doThrow IllegalStateException() }
        val viewModel = viewModel()
        val answers = answersOf(viewModel)

        viewModel.requestLogOut()
        idle()

        assertEquals(listOf(true), answers)
    }

    @Test
    fun logOutIsRefusedWhileAnImportRuns() {
        val viewModel = viewModel()
        val saved = CompletableDeferred<Unit>()
        val job = PreferencesStreams.importNotes(
            CoroutineScope(Dispatchers.Unconfined),
            null,
            {
                saved.await()
                0
            },
            {},
            Dispatchers.Unconfined,
        )
        try {
            assertEquals(R.string.import_in_progress_log_out, viewModel.requestLogOut())
            assertEquals(R.string.import_in_progress_log_out, viewModel.confirmLogOut())
            assertTrue(viewModel.uiState.value.isImportRunning)
        } finally {
            saved.complete(Unit)
            idle()
        }

        assertTrue(job!!.isCompleted)
        assertNull(viewModel.confirmLogOut())
    }

    @Test
    fun theSustainerSwitchMovesTheLauncherIconAndIsStored() {
        val viewModel = viewModel()

        viewModel.onEvent(SettingsEvent.SustainerIconChanged(true))

        assertTrue(stored.getBoolean(SettingsPrefsStore.KEY_SUSTAINER_ICON, false))
        assertTrue(viewModel.uiState.value.sustainerIcon)
    }

    @Test
    fun condensedListIsTrackedOnlyWhenTurnedOff() {
        val viewModel = viewModel()

        viewModel.onEvent(SettingsEvent.CondensedListChanged(true))
        verifyCondensedTracked(times = 0)

        viewModel.onEvent(SettingsEvent.CondensedListChanged(false))
        verifyCondensedTracked(times = 1)
        assertFalse(stored.getBoolean(PrefUtils.PREF_CONDENSED_LIST, true))
    }

    @Test
    fun withoutAnAppLockThePasscodeRowsStayAsTheyAre() {
        val viewModel = viewModel()

        viewModel.refresh()

        assertEquals(SettingsPasscodeState(), viewModel.uiState.value.passcode)

        install(appLock(locked = true, fingerprint = false))
        viewModel.refresh()
        AppLockManager.getInstance().setCurrentAppLock(null)
        viewModel.refresh()

        assertEquals(passcodeOn(FingerprintRow.Available(isChecked = false)), viewModel.uiState.value.passcode)
    }

    @Test
    fun resumingShowsThePasscodeAndFingerprintRows() {
        val lock = appLock(locked = true, fingerprint = true)
        install(lock)
        val viewModel = viewModel()

        viewModel.refresh()

        assertEquals(passcodeOn(FingerprintRow.Available(isChecked = true)), viewModel.uiState.value.passcode)

        whenever(lock.isFingerprintEnabled()).thenReturn(false)
        viewModel.refresh()

        assertEquals(passcodeOn(FingerprintRow.Available(isChecked = false)), viewModel.uiState.value.passcode)

        biometrics(PasscodeBiometricAvailability.NONE_ENROLLED)
        viewModel.refresh()

        assertEquals(passcodeOn(FingerprintRow.NoneEnrolled), viewModel.uiState.value.passcode)

        biometrics(PasscodeBiometricAvailability.UNAVAILABLE)
        viewModel.refresh()

        assertEquals(passcodeOn(FingerprintRow.Hidden), viewModel.uiState.value.passcode)

        biometrics(PasscodeBiometricAvailability.AVAILABLE)
        whenever(lock.isPasswordLocked()).thenReturn(false)
        viewModel.refresh()

        assertEquals(SettingsPasscodeState(), viewModel.uiState.value.passcode)
    }

    @Test
    fun aRefusedFingerprintSwitchShowsTheStoredValue() {
        val lock = appLock(locked = true, fingerprint = false)
        whenever(lock.enableFingerprint()).thenReturn(false)
        whenever(lock.disableFingerprint()).thenReturn(false)
        install(lock)
        val viewModel = viewModel()
        viewModel.refresh()

        viewModel.onFingerprintUnlockChanged(true)

        verify(lock).enableFingerprint()
        assertEquals(passcodeOn(FingerprintRow.Available(isChecked = false)), viewModel.uiState.value.passcode)

        whenever(lock.isFingerprintEnabled()).thenReturn(true)
        viewModel.onFingerprintUnlockChanged(false)

        verify(lock).disableFingerprint()
        assertEquals(passcodeOn(FingerprintRow.Available(isChecked = true)), viewModel.uiState.value.passcode)
    }

    @Test
    fun anAcceptedFingerprintSwitchIsReadBack() {
        val lock = appLock(locked = true, fingerprint = false)
        whenever(lock.enableFingerprint()).thenAnswer {
            whenever(lock.isFingerprintEnabled()).thenReturn(true)
            true
        }
        install(lock)
        val viewModel = viewModel()
        viewModel.refresh()

        viewModel.onFingerprintUnlockChanged(true)

        assertEquals(passcodeOn(FingerprintRow.Available(isChecked = true)), viewModel.uiState.value.passcode)
    }

    @Test
    fun aSavedPasscodeShowsAtOnceAndACanceledScreenOnTheNextResume() {
        val lock = appLock(locked = false, fingerprint = true)
        install(lock)
        val viewModel = viewModel()
        viewModel.refresh()
        whenever(lock.isPasswordLocked()).thenReturn(true)

        viewModel.onManagePasscodeResult(Activity.RESULT_CANCELED)

        assertEquals(SettingsPasscodeState(), viewModel.uiState.value.passcode)

        viewModel.onManagePasscodeResult(Activity.RESULT_OK)

        assertEquals(passcodeOn(FingerprintRow.Available(isChecked = true)), viewModel.uiState.value.passcode)

        whenever(lock.isPasswordLocked()).thenReturn(false)
        viewModel.onManagePasscodeResult(Activity.RESULT_CANCELED)
        viewModel.refresh()

        assertEquals(SettingsPasscodeState(), viewModel.uiState.value.passcode)
    }

    @Test
    fun aPasscodeReadThatThrowsLeavesThatRowAsItIs() {
        val lock = appLock(locked = true, fingerprint = true)
        install(lock)
        val viewModel = viewModel()
        viewModel.refresh()
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = mock {
            on { availability(any()) } doThrow SecurityException()
        }

        viewModel.refresh()

        assertEquals(passcodeOn(FingerprintRow.Available(isChecked = true)), viewModel.uiState.value.passcode)

        whenever(lock.isPasswordLocked()).thenThrow(IllegalStateException())
        viewModel.refresh()

        assertEquals(passcodeOn(FingerprintRow.Available(isChecked = true)), viewModel.uiState.value.passcode)
    }

    private fun appLock(locked: Boolean, fingerprint: Boolean) = mock<AbstractAppLock> {
        on { isPasswordLocked() } doReturn locked
        on { isFingerprintEnabled() } doReturn fingerprint
    }

    private fun install(lock: AbstractAppLock) {
        AppLockManager.getInstance().setCurrentAppLock(lock)
        biometrics(PasscodeBiometricAvailability.AVAILABLE)
    }

    private fun biometrics(availability: PasscodeBiometricAvailability) {
        AbstractPasscodeKeyboardActivity.biometricGatewayOverride = FakeBiometricGateway(availability)
    }

    private fun passcodeOn(fingerprint: FingerprintRow) =
        SettingsPasscodeState(isPasscodeEnabled = true, fingerprint = fingerprint)

    private fun bucketListener(): Bucket.Listener<Preferences> =
        argumentCaptor<Bucket.Listener<Preferences>>().run {
            verify(bucket).addListener(capture())
            firstValue
        }

    private fun viewModel(): SettingsViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = SettingsViewModel(
                context,
                SettingsPrefsStore(context),
                bucket,
                SimperiumPreferencesRepository(bucket, stored, Dispatchers.Unconfined, Dispatchers.Unconfined),
                simperium,
                notesRepository,
                savedState,
            ) as T
        }
        return ViewModelProvider(store, factory)[SettingsViewModel::class.java]
    }

    private fun objectIsMissing() {
        doThrow(BucketObjectMissingException()).whenever(bucket).get(any())
    }

    private fun keep(enabled: Boolean) {
        stored.edit().putBoolean(PrefUtils.PREF_ANALYTICS, enabled).commit()
    }

    private fun kept() = stored.getBoolean(PrefUtils.PREF_ANALYTICS, true)

    private fun pendingCheck(): CompletableDeferred<Boolean> {
        val answer = CompletableDeferred<Boolean>()
        notesRepository.stub { onBlocking { hasUnsyncedNotes() } doSuspendableAnswer { answer.await() } }
        return answer
    }

    private fun answersOf(viewModel: SettingsViewModel): List<Boolean> {
        val answers = mutableListOf<Boolean>()
        viewModel.unsyncedNotesChecks.onEach { answers.add(it) }.launchIn(CoroutineScope(Dispatchers.Unconfined))
        return answers
    }

    private fun verifySignInTracked(times: Int) = analytics.verify(
        {
            AnalyticsTracker.track(
                Stat.USER_SIGNED_IN,
                AnalyticsTracker.CATEGORY_USER,
                "signed_in_from_preferences_activity",
            )
        },
        times(times),
    )

    private fun verifyAccountCreationTracked(times: Int) = analytics.verify(
        {
            AnalyticsTracker.track(
                Stat.USER_ACCOUNT_CREATED,
                AnalyticsTracker.CATEGORY_USER,
                "account_created_from_preferences_activity",
            )
        },
        times(times),
    )

    private fun verifyCondensedTracked(times: Int) = analytics.verify(
        {
            AnalyticsTracker.track(
                Stat.SETTINGS_LIST_CONDENSED_ENABLED,
                AnalyticsTracker.CATEGORY_USER,
                "condensed_list_preference",
            )
        },
        times(times),
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
