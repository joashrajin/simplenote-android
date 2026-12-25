package com.automattic.simplenote

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.CursorAdapter
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.WordPressUtils
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.never
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.wordpress.passcodelock.AbstractAppLock
import org.wordpress.passcodelock.AppLockManager
import org.wordpress.passcodelock.DefaultAppLock
import org.wordpress.passcodelock.PasscodeUnlockActivity
import java.time.Duration

/** The editor a share opens without the passcode shows no other notes or tags until an unlock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharedNoteSuggestionsTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<NoteEditorActivity>
    private var previousLock: AbstractAppLock? = null

    @Before
    fun openEditor() {
        application = ApplicationProvider.getApplicationContext()
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        previousLock = AppLockManager.getInstance().getAppLock()
        saveNote("other-note", "Alpha plans")
        saveNote(SHARED_KEY, "Shared text")
        val tag: Tag = application.mBuckets.tags.newObject("alpha")
        tag.name = "alpha"
        tag.save()
        waitUntil("the notes and tag are stored") {
            application.mBuckets.notes.count() == 2 && application.mBuckets.tags.count() == 1
        }
    }

    @After
    fun closeEditor() {
        runCatching { controller.pause().stop().destroy() }
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .remove(PrefUtils.PREF_WORDPRESS_SITES)
            .commit()
        AppLockManager.getInstance().setCurrentAppLock(previousLock)
    }

    @Test
    fun nothingIsSuggestedUntilAnUnlock() {
        openFromShare(hasPasscode = true)

        assertNull(suggestions(NOTE_ADAPTER))
        assertNull(suggestions(TAG_ADAPTER))

        // Leaving the editor ends the exemption, and coming back takes the passcode.
        controller.pause()
        controller.resume()
        idle()

        assertEquals(1, suggestions(NOTE_ADAPTER))
        assertEquals(1, suggestions(TAG_ADAPTER))
    }

    @Test
    fun nothingIsSuggestedWhileAnUnlockIsPending() {
        openFromShare(hasPasscode = true, isExempt = false)

        lock().forcePasswordLock()

        assertNull(suggestions(NOTE_ADAPTER))
        assertNull(suggestions(TAG_ADAPTER))
    }

    @Test
    fun nothingIsSuggestedAfterTheExemptionMovesToAnotherTask() {
        openFromShare(hasPasscode = true)

        lock().setExemptActivities(arrayOf(NoteEditorActivity::class.java.name), controller.get().taskId + 1)

        assertNull(suggestions(NOTE_ADAPTER))
        assertNull(suggestions(TAG_ADAPTER))
    }

    @Test
    fun nothingIsSuggestedAfterATabSwitchOnceTheExemptionHasMoved() {
        openFromShare(hasPasscode = true)
        lock().setExemptActivities(arrayOf(NoteEditorActivity::class.java.name), controller.get().taskId + 1)

        // As the pager does between Preview and Edit, without the activity resuming.
        val editor = editor()
        listOf(Lifecycle.State.STARTED, Lifecycle.State.RESUMED).forEach { state ->
            controller.get().supportFragmentManager.beginTransaction().setMaxLifecycle(editor, state).commitNow()
        }

        assertNull(suggestions(NOTE_ADAPTER))
        assertNull(suggestions(TAG_ADAPTER))
    }

    @Test
    fun anEditorLeftInAnotherTaskKeepsTheExemption() {
        openFromShare(hasPasscode = true)
        lock().setExemptActivities(arrayOf(NoteEditorActivity::class.java.name), controller.get().taskId + 1)

        controller.pause()

        assertEquals(1, lock().getExemptActivities().size)
    }

    @Test
    fun aShareWithNoPasscodeSuggestsAsUsual() {
        openFromShare(hasPasscode = false)

        assertEquals(1, suggestions(NOTE_ADAPTER))
        assertEquals(1, suggestions(TAG_ADAPTER))
    }

    @Test
    fun aLinkInASharedNoteAsksForThePasscodeFromItsEditor() {
        openFromShare(hasPasscode = true)
        // As the share leaves it.
        lock().setOneTimeTimeout(0)

        SimplenoteLinkify.openNote(controller.get(), "other-note")

        assertEquals(
            listOf(NoteEditorActivity::class.java.name, PasscodeUnlockActivity::class.java.name),
            startedScreens()
        )
        // Answered, the linked note's editor asks no second time.
        (lock() as DefaultAppLock).unlockWithBiometric()
        controller.pause()
        (lock() as DefaultAppLock).onActivityResumed(controller.get())
        assertFalse(lock().isUnlockPending())
    }

    @Test
    fun aSecondTapOnALinkInASharedNoteOpensNothingMore() {
        openFromShare(hasPasscode = true)

        SimplenoteLinkify.openNote(controller.get(), "other-note")
        SimplenoteLinkify.openNote(controller.get(), "other-note")

        assertEquals(
            listOf(NoteEditorActivity::class.java.name, PasscodeUnlockActivity::class.java.name),
            startedScreens()
        )
        // Back in the shared note after an unlock, its links open again.
        (lock() as DefaultAppLock).unlockWithBiometric()
        controller.pause()
        controller.resume()
        idle()
        SimplenoteLinkify.openNote(controller.get(), "other-note")

        assertEquals(listOf(NoteEditorActivity::class.java.name), startedScreens())
    }

    @Test
    fun aLinkedNoteOpensAsUsualFromAnEditorOpenedWithThePasscode() {
        openFromShare(hasPasscode = true, isExempt = false)

        SimplenoteLinkify.openNote(controller.get(), "other-note")

        assertEquals(listOf(NoteEditorActivity::class.java.name), startedScreens())
        assertFalse(lock().isUnlockPending())
    }

    @Test
    fun publishToWordPressAsksForPasscodeFromSharedNote() {
        openFromShare(hasPasscode = true)
        cacheWordPressSite()

        mockStatic(WordPressUtils::class.java).use { wordPressUtils ->
            wordPressUtils.`when`<Boolean> { WordPressUtils.hasWPToken(anyOrNull()) }.thenReturn(true)

            clickPublishToWordPress()

            assertEquals(listOf(PasscodeUnlockActivity::class.java.name), startedScreens())
            assertNull(controller.get().supportFragmentManager.findFragmentByTag(WordPressDialogFragment.DIALOG_TAG))
            wordPressUtils.verify({ WordPressUtils.getSites(anyOrNull(), any()) }, never())

            // Back in the shared note after an unlock, publishing to WordPress opens normally.
            (lock() as DefaultAppLock).unlockWithBiometric()
            controller.pause()
            controller.resume()
            idle()

            clickPublishToWordPress()

            assertNotNull(controller.get().supportFragmentManager.findFragmentByTag(WordPressDialogFragment.DIALOG_TAG))
        }
    }

    @Test
    fun publishToWordPressOpensAsUsualFromUnlockedEditor() {
        openFromShare(hasPasscode = true, isExempt = false)
        cacheWordPressSite()

        mockStatic(WordPressUtils::class.java).use { wordPressUtils ->
            wordPressUtils.`when`<Boolean> { WordPressUtils.hasWPToken(anyOrNull()) }.thenReturn(true)

            clickPublishToWordPress()

            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertNotNull(controller.get().supportFragmentManager.findFragmentByTag(WordPressDialogFragment.DIALOG_TAG))
        }
    }

    @Test
    fun wordPressDialogDismissesItselfWhenUnlockIsPending() {
        openFromShare(hasPasscode = true, isExempt = false)
        cacheWordPressSite()
        lock().forcePasswordLock()

        mockStatic(WordPressUtils::class.java).use { wordPressUtils ->
            wordPressUtils.`when`<Boolean> { WordPressUtils.hasWPToken(anyOrNull()) }.thenReturn(true)

            val dialog = WordPressDialogFragment()
            dialog.show(controller.get().supportFragmentManager, WordPressDialogFragment.DIALOG_TAG)
            idle()

            assertNull(controller.get().supportFragmentManager.findFragmentByTag(WordPressDialogFragment.DIALOG_TAG))
            wordPressUtils.verify({ WordPressUtils.getSites(anyOrNull(), any()) }, never())
        }
    }

    private fun cacheWordPressSite() {
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putString(PrefUtils.PREF_WORDPRESS_SITES, """[{"name":"Blog A","URL":"a.example.com"}]""")
            .commit()
    }

    private fun clickPublishToWordPress() {
        editor().shareNote()
        idle()
        val shareSheet = controller.get().supportFragmentManager
            .findFragmentByTag(ShareBottomSheetDialog.TAG) as ShareBottomSheetDialog
        shareSheet.dialog!!.findViewById<View>(R.id.share_wp_post).performClick()
        idle()
    }

    // The note loads in the background. Waits for a screen, then takes any that follow it.
    private fun startedScreens(): List<String?> {
        val screens = mutableListOf<String?>()
        fun takeStarted() {
            while (true) {
                screens += shadowOf(controller.get()).nextStartedActivity?.component?.className ?: break
            }
        }
        waitUntil("the linked note opens") {
            takeStarted()
            screens.isNotEmpty()
        }
        idle()
        takeStarted()
        // Robolectric hands them out newest first.
        return screens.asReversed()
    }

    private fun saveNote(key: String, content: String) {
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = content
        note.save()
    }

    private fun openFromShare(hasPasscode: Boolean, isExempt: Boolean = true) {
        val lock = object : DefaultAppLock(application) {
            override fun isPasswordLocked(): Boolean = hasPasscode
        }
        if (isExempt) {
            lock.setExemptActivities(arrayOf(NoteEditorActivity::class.java.name))
        }
        AppLockManager.getInstance().setCurrentAppLock(lock)
        val intent = Intent(application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, SHARED_KEY)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        idle()
    }

    private fun lock(): AbstractAppLock = checkNotNull(AppLockManager.getInstance().getAppLock())

    // The number of rows offered for "alp", or null when nothing is queried.
    private fun suggestions(adapterField: String): Int? {
        val adapter = ReflectionHelpers.getField<CursorAdapter>(editor(), adapterField)
        return adapter.runQueryOnBackgroundThread("alp")?.use { it.count }
    }

    private fun editor(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) {
                return
            }

            Thread.sleep(20)
        }

        throw AssertionError("Timed out waiting until $what")
    }

    companion object {
        private const val SHARED_KEY = "shared-note"
        private const val NOTE_ADAPTER = "mLinkAutocompleteAdapter"
        private const val TAG_ADAPTER = "mTagAutocompleteAdapter"
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        // The Simperium client loads a version 1 key store, which Robolectric refuses unless told otherwise.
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
