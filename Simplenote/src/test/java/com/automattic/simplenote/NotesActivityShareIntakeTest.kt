package com.automattic.simplenote

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.activity.result.ActivityResult
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.utils.PendingShareStore
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.ShareIntentHandler
import com.simperium.Simperium
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.shadows.ShadowToast
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executor
import javax.inject.Inject

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NotesActivityShareIntakeTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var pendingShareStore: PendingShareStore

    @Inject
    lateinit var simperium: Simperium

    private val activityControllers = mutableListOf<ActivityController<NotesActivity>>()

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        hiltRule.inject()
        pendingShareStore.clear()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        setSignedIn(true)
    }

    @After
    fun tearDown() {
        pendingShareStore.clear()
        NoteListAdapter.setDiffExecutorForTesting(null)
        activityControllers.asReversed().filterNot { it.get().isDestroyed }.forEach { it.destroy() }
        activityControllers.clear()
    }

    @Test
    fun styledSpannableShareCreatesNoteAndOpensEditor() {
        val controller = launchController()
        val repository = recordStreams(controller.get())
        val styledText = SpannableString("Styled paragraph").apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        controller.newIntent(
            Intent(appContext(), NotesActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_TEXT, styledText)
        )
        idle()

        assertEquals(listOf("Styled paragraph"), repository.created)
        val request = checkNotNull(shadowOf(controller.get()).nextStartedActivityForResult)
        assertEquals(NoteEditorActivity::class.java.name, request.intent.component?.className)
    }

    @Test
    fun extraStreamUtf8FileCreatesNoteAndOpensEditor() {
        val controller = launchController()
        val repository = recordStreams(controller.get())
        val uri = Uri.parse("content://com.example.share/sample.md")
        shadowOf(appContext().contentResolver).registerInputStream(
            uri,
            ByteArrayInputStream("# Shared file\n\nLine 2".toByteArray(StandardCharsets.UTF_8))
        )

        controller.newIntent(
            Intent(appContext(), NotesActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_STREAM, uri)
        )
        awaitCondition { repository.created.isNotEmpty() }

        assertEquals(listOf("# Shared file\n\nLine 2"), repository.created)
        val request = checkNotNull(shadowOf(controller.get()).nextStartedActivityForResult)
        assertEquals(NoteEditorActivity::class.java.name, request.intent.component?.className)
    }

    @Test
    fun bothVoiceShareActionsSaveWithoutSubjectOrOpeningEditorAndShowToast() {
        val controller = launchController()
        val repository = recordStreams(controller.get())

        for (action in listOf(
            ShareIntentHandler.ACTION_VOICE_SEND_GM,
            ShareIntentHandler.ACTION_VOICE_SEND_SEARCH,
        )) {
            controller.newIntent(
                Intent(appContext(), NotesActivity::class.java)
                    .setAction(action)
                    .putExtra(Intent.EXTRA_SUBJECT, "Note to self")
                    .putExtra(Intent.EXTRA_TEXT, "Voice text $action")
            )
            idle()

            assertNull(shadowOf(controller.get()).nextStartedActivityForResult)
            assertTrue(appLock().getExemptActivities().isEmpty())
            assertEquals(appContext().getString(R.string.share_voice_note_saved), ShadowToast.getTextOfLatestToast())
        }

        assertEquals(
            listOf(
                "Voice text ${ShareIntentHandler.ACTION_VOICE_SEND_GM}",
                "Voice text ${ShareIntentHandler.ACTION_VOICE_SEND_SEARCH}",
            ),
            repository.created
        )
    }

    @Test
    fun shareWhileSignedOutStagesPayloadAndCreatesNoteAfterStandardLogin() {
        setSignedIn(false)
        val shareIntent = Intent(appContext(), NotesActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_TEXT, "Signed out share")

        val controller = launchController(shareIntent)
        val activity = controller.get()
        val repository = recordStreams(activity)

        val loginRequest = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
        assertEquals(SimplenoteAuthenticationActivity::class.java.name, loginRequest.intent.component?.className)
        assertEquals(appContext().getString(R.string.share_sign_in_required), ShadowToast.getTextOfLatestToast())
        assertTrue(repository.created.isEmpty())

        // Simulate successful standard login return
        setSignedIn(true)
        controller.pause().resume()
        idle()

        assertEquals(listOf("Signed out share"), repository.created)
        val editorRequest = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
        assertEquals(NoteEditorActivity::class.java.name, editorRequest.intent.component?.className)
    }

    @Test
    fun shareWhileSignedOutSurvivesTaskClearingRestartAfterMagicLinkLogin() {
        setSignedIn(false)
        val shareIntent = Intent(appContext(), NotesActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_TEXT, "Magic link share")

        val firstController = launchController(shareIntent)
        assertEquals(
            SimplenoteAuthenticationActivity::class.java.name,
            checkNotNull(shadowOf(firstController.get()).nextStartedActivityForResult).intent.component?.className
        )
        firstController.pause().stop().destroy()

        // Simulate magic-link login finishing and launching a fresh NotesActivity
        setSignedIn(true)
        val secondController = launchController(Intent(appContext(), NotesActivity::class.java))
        idle()

        val editorRequest = checkNotNull(shadowOf(secondController.get()).nextStartedActivityForResult)
        assertEquals(NoteEditorActivity::class.java.name, editorRequest.intent.component?.className)
        assertNull(pendingShareStore.consume())
    }

    @Test
    fun canceledLoginClearsPendingShare() {
        setSignedIn(false)
        val shareIntent = Intent(appContext(), NotesActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_TEXT, "Will be canceled")

        val controller = launchController(shareIntent)
        val activity = controller.get()

        NotesActivity::class.java
            .getDeclaredMethod("onLoginResult", ActivityResult::class.java)
            .apply { isAccessible = true }
            .invoke(activity, ActivityResult(Activity.RESULT_CANCELED, null))

        assertTrue(activity.isFinishing)
        assertNull(pendingShareStore.consume())
    }

    @Test
    fun emptyAndBinarySharesShowLocalizedErrorsAndClearAppLockExemption() {
        val controller = launchController()
        val repository = recordStreams(controller.get())

        controller.newIntent(
            Intent(appContext(), NotesActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_TEXT, "")
        )
        idle()
        assertEquals(appContext().getString(R.string.share_error_empty), ShadowToast.getTextOfLatestToast())
        assertTrue(appLock().getExemptActivities().isEmpty())

        val binaryUri = Uri.parse("content://com.example.share/binary.bin")
        shadowOf(appContext().contentResolver).registerInputStream(
            binaryUri,
            ByteArrayInputStream(byteArrayOf(0x00, 0x01, 0x02))
        )
        controller.newIntent(
            Intent(appContext(), NotesActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_STREAM, binaryUri)
        )
        awaitCondition {
            ShadowToast.getTextOfLatestToast() == appContext().getString(R.string.share_error_unsupported_file)
        }

        assertTrue(repository.created.isEmpty())
        assertTrue(appLock().getExemptActivities().isEmpty())
    }

    @Test
    fun noteCreationFailureShowsErrorToastAndClearsAppLockExemption() {
        val controller = launchController()
        val repository = recordStreams(controller.get(), failCreate = true)

        controller.newIntent(
            Intent(appContext(), NotesActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_TEXT, "Will fail")
        )
        idle()

        assertTrue(repository.created.isEmpty())
        assertTrue(appLock().getExemptActivities().isEmpty())
        assertEquals(
            appContext().getString(R.string.share_error_create_note_failed),
            ShadowToast.getTextOfLatestToast()
        )
        assertNull(shadowOf(controller.get()).nextStartedActivityForResult)
    }

    private fun setSignedIn(signedIn: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(appContext()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, !signedIn)
            .commit()
        simperium.user.status = if (signedIn) User.Status.AUTHORIZED else User.Status.NOT_AUTHORIZED
    }

    private fun launchController(
        intent: Intent = Intent(appContext(), NotesActivity::class.java),
    ): ActivityController<NotesActivity> {
        val controller = Robolectric.buildActivity(NotesActivity::class.java, intent).setup()
        activityControllers += controller
        ScreenshotHarness.settle()
        return controller
    }

    private fun recordStreams(
        activity: NotesActivity,
        failCreate: Boolean = false,
    ): RecordingNotesRepository {
        val repository = RecordingNotesRepository(failCreate = failCreate)
        NotesActivity::class.java.getDeclaredField("mNotesActivityStreams")
            .apply { isAccessible = true }
            .set(activity, NotesActivityStreams(repository, activity.lifecycleScope))
        return repository
    }

    private fun awaitCondition(timeoutMillis: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) {
                return
            }
            Thread.sleep(20)
        }
        idle()
        assertTrue("Condition not met within ${timeoutMillis}ms", condition())
    }

    private fun appLock(): AbstractAppLock = checkNotNull(AppLockManager.getInstance().getAppLock())

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private class RecordingNotesRepository(
        private val delegate: NotesRepository = ScreenshotNotesRepository(),
        private val failCreate: Boolean = false,
    ) : NotesRepository by delegate {
        val created = mutableListOf<String>()

        override suspend fun createNote(content: String, key: String?): Note {
            if (failCreate) {
                throw IllegalStateException("create failed")
            }
            created += content
            return delegate.createNote(content, key)
        }
    }
}
