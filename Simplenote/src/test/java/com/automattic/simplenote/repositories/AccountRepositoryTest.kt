package com.automattic.simplenote.repositories

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.CoroutineTestRule
import com.automattic.simplenote.Simplenote
import com.automattic.simplenote.models.Account
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.utils.WordPressTokenStore
import com.simperium.Simperium
import com.simperium.android.AndroidClient
import com.simperium.client.Bucket
import com.simperium.client.User
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Characterization tests for the [AccountRepository] contract's authorization and cancellation edges. */
@ExperimentalCoroutinesApi
class AccountRepositoryTest {
    @get:Rule
    val coroutinesTestRule = CoroutineTestRule(UnconfinedTestDispatcher())

    private val simperium: Simperium = mock()
    private val accountBucket: Bucket<Account> = mock()
    private val notesBucket: Bucket<Note> = mock()
    private val tagsBucket: Bucket<Tag> = mock()
    private val preferencesBucket: Bucket<Preferences> = mock()
    private val context: Context = mock()

    @Before
    fun stubRestoredNotes() {
        val restoredNotes = preferencesWith(editor())
        whenever(context.getSharedPreferences("restored_notes", Context.MODE_PRIVATE)).thenReturn(restoredNotes)
    }

    private fun repository(
        mainDispatcher: CoroutineDispatcher = coroutinesTestRule.testDispatcher,
        ioDispatcher: CoroutineDispatcher = coroutinesTestRule.testDispatcher,
    ) = SimperiumAccountRepository(
        simperium,
        accountBucket,
        notesBucket,
        tagsBucket,
        preferencesBucket,
        BackgroundWrites(),
        ioDispatcher,
        mainDispatcher,
        context,
    )

    @Test
    fun sessionFollowsTheAccessTokenRatherThanTheAuthorizedStatus() {
        val user = User().apply {
            email = "test@test.com"
            accessToken = "token123"
            status = User.Status.NOT_AUTHORIZED
        }
        whenever(simperium.user).thenReturn(user)
        val repository = repository()

        assertEquals(UserSession.AuthorizedUser(user), repository.session())
        assertFalse(repository.isLoggedIn())
    }

    @Test
    fun verificationStatusIgnoresTheAuthorizationState() = runTest {
        whenever(simperium.user).thenReturn(User().apply {
            email = "test@test.com"
            status = User.Status.NOT_AUTHORIZED
        })
        val account = mock<Account>()
        whenever(account.hasVerifiedEmail("test@test.com")).thenReturn(true)
        whenever(accountBucket.get(Account.KEY_EMAIL_VERIFICATION)).thenReturn(account)

        assertEquals(AccountStatus.Verified, repository().verificationStatus())
    }

    @Test
    fun accountChangesReportsVerificationKeyRemovalEvenWithoutASessionEmail() = runTest {
        whenever(simperium.user).thenReturn(null)
        val repository = repository()
        val statuses = mutableListOf<AccountStatus>()
        val job = launch(coroutinesTestRule.testDispatcher) { repository.accountChanges().collect { statuses.add(it) } }
        runCurrent()
        val listener = accountChangeListener()

        listener.onNetworkChange(accountBucket, Bucket.ChangeType.REMOVE, Account.KEY_EMAIL_VERIFICATION)
        runCurrent()

        assertEquals(listOf(AccountStatus.Unverified(hasSentEmail = false)), statuses)
        job.cancel()
    }

    @Test
    fun accountChangesIgnoresRemovalOfAnotherKey() = runTest {
        whenever(simperium.user).thenReturn(User().apply { email = "test@test.com" })
        val account = mock<Account>()
        whenever(account.hasVerifiedEmail("test@test.com")).thenReturn(true)
        whenever(accountBucket.get(Account.KEY_EMAIL_VERIFICATION)).thenReturn(account)
        val repository = repository()
        val statuses = mutableListOf<AccountStatus>()
        val job = launch(coroutinesTestRule.testDispatcher) { repository.accountChanges().collect { statuses.add(it) } }
        runCurrent()

        accountChangeListener().onNetworkChange(accountBucket, Bucket.ChangeType.REMOVE, "some-other-key")
        runCurrent()

        assertEquals(emptyList<AccountStatus>(), statuses)
        job.cancel()
    }

    @Test
    fun loginWithTokenFinishesAfterTheCallerIsCancelled() = runTest {
        val user = User()
        whenever(simperium.user).thenReturn(user)
        val editor = editor()
        val preferences = preferencesWith(editor)
        val repository = repository(StandardTestDispatcher(coroutinesTestRule.testDispatcher.scheduler))

        Mockito.mockStatic(AndroidClient::class.java).use { androidClient ->
            androidClient.`when`<SharedPreferences> { AndroidClient.sharedPreferences(context) }
                .thenReturn(preferences)

            val job = launch(coroutinesTestRule.testDispatcher) { repository.loginWithToken("test@test.com", "token") }
            runCurrent()
            job.cancel()
            advanceUntilIdle()

            assertEquals(User.Status.AUTHORIZED, user.status)
            assertEquals("test@test.com", user.email)
            assertEquals("token", user.accessToken)
            verify(editor).apply()
        }
    }

    @Test
    fun logoutFinishesAfterTheCallerIsCancelled() = runTest {
        val tokenStore = mock<WordPressTokenStore>()
        whenever(tokenStore.clearTokenWithRetry()).thenReturn(true)
        val login = preferencesWith(editor())
        whenever(context.getSharedPreferences("simperium", Context.MODE_PRIVATE)).thenReturn(login)
        val scrollPreferences = preferencesWith(editor())
        val syncPreferences = preferencesWith(editor())
        whenever(context.getSharedPreferences(Simplenote.SCROLL_POSITION_PREFERENCES, Context.MODE_PRIVATE))
            .thenReturn(scrollPreferences)
        whenever(context.getSharedPreferences(Simplenote.SYNC_TIME_PREFERENCES, Context.MODE_PRIVATE))
            .thenReturn(syncPreferences)
        val loginCopy = preferencesWith(editor())
        whenever(context.getSharedPreferences("backup_login", Context.MODE_PRIVATE)).thenReturn(loginCopy)
        val repository = repository(ioDispatcher = StandardTestDispatcher(coroutinesTestRule.testDispatcher.scheduler))

        mockLogoutStatics(tokenStore, preferencesWith(editor())).use {
            val job = launch(coroutinesTestRule.testDispatcher) { repository.logout() }
            runCurrent()
            job.cancel()
            advanceUntilIdle()

            verify(simperium).deauthorizeUser()
            verify(accountBucket).reset()
            verify(preferencesBucket).stop()
            verify(tokenStore).clearTokenWithRetry()
        }
    }

    private fun accountChangeListener(): Bucket.OnNetworkChangeListener<Account> =
        argumentCaptor<Bucket.OnNetworkChangeListener<Account>>().run {
            verify(accountBucket).addOnNetworkChangeListener(capture())
            firstValue
        }

    private fun editor(): SharedPreferences.Editor = mock<SharedPreferences.Editor>().also { editor ->
        whenever(editor.putString(any(), any())).thenReturn(editor)
        whenever(editor.remove(any())).thenReturn(editor)
        whenever(editor.clear()).thenReturn(editor)
    }

    private fun preferencesWith(editor: SharedPreferences.Editor): SharedPreferences = mock<SharedPreferences>().also {
        whenever(it.edit()).thenReturn(editor)
    }

    private fun mockLogoutStatics(
        tokenStore: WordPressTokenStore,
        defaultPreferences: SharedPreferences,
    ): AutoCloseable {
        val tokenStoreStatic: MockedStatic<WordPressTokenStore> = Mockito.mockStatic(WordPressTokenStore::class.java)
        tokenStoreStatic.`when`<WordPressTokenStore> { WordPressTokenStore.from(context) }.thenReturn(tokenStore)
        val preferenceManagerStatic: MockedStatic<PreferenceManager> = Mockito.mockStatic(PreferenceManager::class.java)
        preferenceManagerStatic.`when`<SharedPreferences> { PreferenceManager.getDefaultSharedPreferences(context) }
            .thenReturn(defaultPreferences)
        return AutoCloseable {
            tokenStoreStatic.close()
            preferenceManagerStatic.close()
        }
    }
}
