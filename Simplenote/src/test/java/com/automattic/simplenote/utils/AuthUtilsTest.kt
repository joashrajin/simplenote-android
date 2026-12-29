package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.AccountStreams
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.repositories.AccountRepository
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AuthUtilsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun logOutClearsPendingSharesOffMainThreadAndRunsSideEffectsAfterCleanup() {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "auth-utils-io") }
        val clearThread = AtomicReference<String>()
        val events = mutableListOf<String>()
        val logoutGate = CompletableDeferred<Unit>()
        val completed = CountDownLatch(1)

        val user = User().apply { accessToken = "stored-token" }
        val simperium = mock<Simperium> { on { this.user } doReturn user }
        val pendingShareStore = mock<PendingShareStore> {
            on { clear() } doAnswer {
                clearThread.set(Thread.currentThread().name)
                events.add("pending-shares-clear")
                Unit
            }
        }
        val entryPoint = mock<PendingSharesEntryPoint> {
            on { simperium() } doReturn simperium
            on { pendingShareStore() } doReturn pendingShareStore
            on { ioDispatcher() } doReturn ioExecutor.asCoroutineDispatcher()
        }
        val repository = mock<AccountRepository> {
            onBlocking { logout() } doSuspendableAnswer {
                events.add("repo-logout-start")
                logoutGate.await()
                events.add("repo-logout-end")
                Unit
            }
        }
        val appLock = mock<AbstractAppLock> {
            on { setPassword("") } doAnswer {
                events.add("passcode-clear")
                true
            }
        }
        val previousAppLock = AppLockManager.getInstance().getAppLock()
        AppLockManager.getInstance().setCurrentAppLock(appLock)

        val entryPointStatic = Mockito.mockStatic(EntryPointAccessors::class.java)
        val accountStreamsStatic = Mockito.mockStatic(AccountStreams::class.java, Mockito.CALLS_REAL_METHODS)
        val analyticsStatic = Mockito.mockStatic(AnalyticsTracker::class.java)
        val widgetUtilsStatic = Mockito.mockStatic(WidgetUtils::class.java)
        val sharedNoteDir = File(context.applicationContext.cacheDir, "shared_notes")
        val sharedNoteFile = File(File(sharedNoteDir, "sample"), "note.txt").apply {
            parentFile?.mkdirs()
            writeText("shared note")
        }
        try {
            entryPointStatic.`when`<PendingSharesEntryPoint> {
                EntryPointAccessors.fromApplication(context.applicationContext, PendingSharesEntryPoint::class.java)
            }.thenReturn(entryPoint)
            accountStreamsStatic.`when`<AccountRepository> {
                AccountStreams.accountRepository(context.applicationContext)
            }.thenReturn(repository)
            analyticsStatic.`when`<Unit> { AnalyticsTracker.refreshMetadata(null) }.thenAnswer {
                events.add("analytics-refresh")
                null
            }
            widgetUtilsStatic.`when`<Unit> { WidgetUtils.updateNoteWidgets(context.applicationContext) }.thenAnswer {
                events.add("widgets-update")
                null
            }

            AuthUtils.logOut(context) {
                events.add("callback")
                completed.countDown()
            }

            // Storage cleanup is still running, so post-logout side effects must not have fired yet.
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(events.contains("widgets-update"))
            assertFalse(events.contains("callback"))

            logoutGate.complete(Unit)
            awaitLogout(completed)
            assertTrue("Expected auth-utils-io, got ${clearThread.get()}", clearThread.get().startsWith("auth-utils-io"))
            assertFalse("Expected shared note file to be deleted on logout", sharedNoteFile.exists())
            assertFalse("Expected shared note directory to be deleted on logout", sharedNoteDir.exists())
            assertEquals(
                listOf(
                    "pending-shares-clear",
                    "repo-logout-start",
                    "repo-logout-end",
                    "analytics-refresh",
                    "passcode-clear",
                    "widgets-update",
                    "callback",
                ),
                events,
            )
        } finally {
            AppLockManager.getInstance().setCurrentAppLock(previousAppLock)
            sharedNoteDir.deleteRecursively()
            entryPointStatic.close()
            accountStreamsStatic.close()
            analyticsStatic.close()
            widgetUtilsStatic.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun logOutPreservesPendingSharesWhenNoLoginIsStored() {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "auth-utils-io") }
        val completed = CountDownLatch(1)
        val user = User().apply { accessToken = null }
        val simperium = mock<Simperium> { on { this.user } doReturn user }
        val pendingShareStore = mock<PendingShareStore>()
        val entryPoint = mock<PendingSharesEntryPoint> {
            on { simperium() } doReturn simperium
            on { pendingShareStore() } doReturn pendingShareStore
            on { ioDispatcher() } doReturn ioExecutor.asCoroutineDispatcher()
        }
        val repository = mock<AccountRepository>()
        val appLock = mock<AbstractAppLock>()
        val previousAppLock = AppLockManager.getInstance().getAppLock()
        AppLockManager.getInstance().setCurrentAppLock(appLock)

        val entryPointStatic = Mockito.mockStatic(EntryPointAccessors::class.java)
        val accountStreamsStatic = Mockito.mockStatic(AccountStreams::class.java, Mockito.CALLS_REAL_METHODS)
        val analyticsStatic = Mockito.mockStatic(AnalyticsTracker::class.java)
        val widgetUtilsStatic = Mockito.mockStatic(WidgetUtils::class.java)
        try {
            entryPointStatic.`when`<PendingSharesEntryPoint> {
                EntryPointAccessors.fromApplication(context.applicationContext, PendingSharesEntryPoint::class.java)
            }.thenReturn(entryPoint)
            accountStreamsStatic.`when`<AccountRepository> {
                AccountStreams.accountRepository(context.applicationContext)
            }.thenReturn(repository)

            AuthUtils.logOut(context) { completed.countDown() }
            awaitLogout(completed)
            verify(pendingShareStore, never()).clear()
        } finally {
            AppLockManager.getInstance().setCurrentAppLock(previousAppLock)
            entryPointStatic.close()
            accountStreamsStatic.close()
            analyticsStatic.close()
            widgetUtilsStatic.close()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun extractEmailFromMagicLinkWithValidEmail() {
        // "test@example.com" base64 encoded without padding or with padding
        val uri = Uri.parse("https://simplenote.com/magic?email=dGVzdEBleGFtcGxlLmNvbQ==")
        val email = AuthUtils.extractEmailFromMagicLink(uri)
        assertEquals("test@example.com", email)
    }

    @Test
    fun extractEmailFromMagicLinkWithMissingEmailParameterReturnsNull() {
        val uri = Uri.parse("https://simplenote.com/magic")
        assertNull(AuthUtils.extractEmailFromMagicLink(uri))
    }

    @Test
    fun extractEmailFromMagicLinkWithMalformedBase64ReturnsNull() {
        val uri = Uri.parse("https://simplenote.com/magic?email=!!!notbase64!!!")
        assertNull(AuthUtils.extractEmailFromMagicLink(uri))
    }

    @Test
    fun extractEmailFromMagicLinkWithEmptyEmailParameterReturnsNull() {
        val uri = Uri.parse("https://simplenote.com/magic?email=")
        assertNull(AuthUtils.extractEmailFromMagicLink(uri))
    }

    @Test
    fun magicLinkLoginInvokesAccountStreamsLogInWithToken() {
        val mockRepo = Mockito.mock(AccountRepository::class.java)
        val accountStreamsStatic: MockedStatic<AccountStreams> = Mockito.mockStatic(AccountStreams::class.java)
        try {
            accountStreamsStatic.`when`<AccountRepository> { AccountStreams.accountRepository(context) }
                .thenReturn(mockRepo)

            val uri = Uri.parse("https://simplenote.com/magic?email=dGVzdEBleGFtcGxlLmNvbQ==&token=testToken123")
            AuthUtils.magicLinkLogin(context, uri)

            accountStreamsStatic.verify {
                AccountStreams.logInWithToken(mockRepo, "test@example.com", "testToken123")
            }
        } finally {
            accountStreamsStatic.close()
        }
    }

    @Test
    fun magicLinkLoginIgnoresLinkWithoutToken() {
        val accountStreamsStatic: MockedStatic<AccountStreams> = Mockito.mockStatic(AccountStreams::class.java)
        try {
            val uri = Uri.parse("https://simplenote.com/magic?email=dGVzdEBleGFtcGxlLmNvbQ==")
            AuthUtils.magicLinkLogin(context, uri)

            accountStreamsStatic.verifyNoInteractions()
        } finally {
            accountStreamsStatic.close()
        }
    }

    @Test
    fun magicLinkLoginIgnoresLinkWithoutEmail() {
        val accountStreamsStatic: MockedStatic<AccountStreams> = Mockito.mockStatic(AccountStreams::class.java)
        try {
            val uri = Uri.parse("https://simplenote.com/magic?token=testToken123")
            AuthUtils.magicLinkLogin(context, uri)

            accountStreamsStatic.verifyNoInteractions()
        } finally {
            accountStreamsStatic.close()
        }
    }

    @Test
    fun aRefusedLoginLinkShowsAnError() {
        val mockRepo = Mockito.mock(AccountRepository::class.java)
        Mockito.mockStatic(AccountStreams::class.java).use { accountStreams ->
            accountStreams.`when`<AccountRepository> { AccountStreams.accountRepository(context) }
                .thenReturn(mockRepo)

            val uri = Uri.parse("https://simplenote.com/magic?email=dGVzdEBleGFtcGxlLmNvbQ==&token=testToken123")
            AuthUtils.magicLinkLogin(context, uri)

            assertEquals(context.getString(R.string.magic_link_general_error), ShadowToast.getTextOfLatestToast())
        }
    }

    @Test
    fun aLogoutGoesOnPastStepsThatFail() {
        val pendingShares = mock<PendingSharesEntryPoint> {
            on { simperium() } doThrow IllegalStateException()
        }
        val repository = mock<AccountRepository>()
        val completed = CountDownLatch(1)
        Mockito.mockStatic(EntryPointAccessors::class.java).use { entryPoints ->
            entryPoints.`when`<PendingSharesEntryPoint> {
                EntryPointAccessors.fromApplication(context.applicationContext, PendingSharesEntryPoint::class.java)
            }.thenReturn(pendingShares)
            Mockito.mockStatic(AccountStreams::class.java, Mockito.CALLS_REAL_METHODS).use { accountStreams ->
                accountStreams.`when`<AccountRepository> {
                    AccountStreams.accountRepository(context.applicationContext)
                }.thenReturn(repository)
                Mockito.mockStatic(AnalyticsTracker::class.java).use { analytics ->
                    analytics.`when`<Unit> { AnalyticsTracker.refreshMetadata(null) }.thenThrow(IllegalStateException())
                    Mockito.mockStatic(WidgetUtils::class.java).use { widgets ->
                        // There is no app lock here, so that step fails too.
                        AuthUtils.logOut(context) { completed.countDown() }
                        awaitLogout(completed)
                        runBlocking {
                            verify(repository).rememberLogout()
                            verify(repository).logout()
                        }
                        widgets.verify { WidgetUtils.updateNoteWidgets(context.applicationContext) }
                    }
                }
            }
        }
    }

    private fun awaitLogout(completed: CountDownLatch) {
        val deadline = System.currentTimeMillis() + 5_000
        while (completed.count > 0 && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("Expected AuthUtils.logOut callback to run", completed.await(1, TimeUnit.SECONDS))
    }
}
