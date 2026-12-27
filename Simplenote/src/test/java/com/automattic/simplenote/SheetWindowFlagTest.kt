package com.automattic.simplenote

import android.app.Activity
import android.os.Looper
import android.view.Window
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.wordpress.passcodelock.AndroidKeyStorePasscodeKeyProvider
import org.wordpress.passcodelock.AppLockManager

/** With a passcode, the windows of the editor's sheets get the same flag as their screen. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SheetWindowFlagTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var scenario: ActivityScenario<TagsActivity>

    @Before
    fun setUp() {
        holdSheetAnimations()
        AndroidKeyStorePasscodeKeyProvider.resetRobolectricKeyForTesting()
        scenario = ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false)
        setPasscode(false)
    }

    @After
    fun tearDown() {
        setPasscode(false)
        scenario.close()
    }

    @Test
    fun infoSheetWithPasscode() = assertFollowsPasscode { show(InfoBottomSheetDialog(), it) }

    @Test
    fun historySheetWithPasscode() = assertFollowsPasscode { show(HistoryBottomSheetDialog(), it) }

    @Test
    fun shareSheetWithPasscode() = assertFollowsPasscode { show(ShareBottomSheetDialog(), it) }

    @Test
    fun aSheetWithoutPasscodeHasNoFlag() {
        val sheet = showOnScreen { show(ShareBottomSheetDialog(), it) }

        assertSecure(false, sheet)
    }

    @Test
    fun anOpenSheetFollowsThePasscodeOnReturn() {
        val sheet = showOnScreen { show(ShareBottomSheetDialog(), it) }

        leaveAndReturn { setPasscode(true) }
        assertSecure(true, sheet)

        leaveAndReturn { setPasscode(false) }
        assertSecure(false, sheet)
    }

    @Test
    fun anOpenSheetFollowsThePasscodeAfterAPause() {
        val sheet = showOnScreen { show(ShareBottomSheetDialog(), it) }

        leaveAndReturn(Lifecycle.State.STARTED) { setPasscode(true) }

        assertSecure(true, sheet)
    }

    private fun assertFollowsPasscode(show: (TagsActivity) -> BottomSheetDialogBase) {
        // The screen sets its own flag when it resumes.
        leaveAndReturn { setPasscode(true) }

        assertSecure(true, showOnScreen(show))
    }

    private fun showOnScreen(show: (TagsActivity) -> BottomSheetDialogBase): BottomSheetDialogBase {
        lateinit var sheet: BottomSheetDialogBase
        scenario.onActivity { sheet = show(it) }
        idle()
        assertTrue(sheet.requireDialog().isShowing)
        return sheet
    }

    private fun show(sheet: InfoBottomSheetDialog, activity: Activity): BottomSheetDialogBase {
        sheet.show((activity as TagsActivity).supportFragmentManager, note())
        return sheet
    }

    private fun show(sheet: HistoryBottomSheetDialog, activity: Activity): BottomSheetDialogBase {
        sheet.show((activity as TagsActivity).supportFragmentManager, note())
        return sheet
    }

    private fun show(sheet: ShareBottomSheetDialog, activity: Activity): BottomSheetDialogBase {
        sheet.show((activity as TagsActivity).supportFragmentManager, note())
        return sheet
    }

    private fun note() = Note("flag-note").apply { content = "Text" }

    private fun leaveAndReturn(away: Lifecycle.State = Lifecycle.State.CREATED, meanwhile: () -> Unit) {
        scenario.moveToState(away)
        meanwhile()
        scenario.moveToState(Lifecycle.State.RESUMED)
        idle()
    }

    private fun setPasscode(isOn: Boolean) {
        val appLock = AppLockManager.getInstance().getAppLock()!!
        assertTrue(appLock.setPassword(if (isOn) "1234" else null))
        assertEquals(isOn, appLock.isPasswordLocked())
    }

    private fun assertSecure(expected: Boolean, sheet: BottomSheetDialogBase) {
        assertEquals("the sheet", expected, sheet.requireDialog().window!!.isSecure())
        scenario.onActivity { assertEquals("its screen", expected, it.window.isSecure()) }
    }

    private fun Window.isSecure() = attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
