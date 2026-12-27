package com.automattic.simplenote

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowToast

/**
 * Pins the share sheet: it shows under [ShareBottomSheetDialog.TAG], fully expanded with collapse skipped, with
 * Publish or Unpublish offered by the note's published state; each action reaches its Fragment Result listener,
 * Publish and Unpublish only when a network is available (a toast otherwise), and "Other" dismisses the sheet after
 * its callback. Only a dismissal of the dialog itself (swipe, back, outside tap) sends the dismissed result;
 * DialogFragment.dismiss() does not.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class ShareBottomSheetDialogTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var scenario: ActivityScenario<TagsActivity>
    private lateinit var activity: FragmentActivity
    private lateinit var host: Fragment
    private val events = mutableListOf<String>()

    @Before
    fun setUp() {
        scenario = ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false)
        scenario.onActivity { activity = it }
        host = Fragment()
        activity.supportFragmentManager.beginTransaction().add(host, "share-host").commitNow()
        registerResultListener(activity, host)
        // NetworkUtils reads NetworkCapabilities, and Robolectric's default network has none.
        val online = ShadowNetworkCapabilities.newInstance()
        shadowOf(online).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(connectivity()).setNetworkCapabilities(connectivity().activeNetwork, online)
    }

    @After
    fun tearDown() {
        scenario.close()
    }

    @Test
    fun tagIsTheSimpleClassName() {
        assertEquals("ShareBottomSheetDialog", ShareBottomSheetDialog.TAG)
    }

    @Test
    fun showsUnderItsTagFullyExpandedWithCollapseSkipped() {
        val sheet = show(note(published = false))

        assertSame(sheet, activity.supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG))
        val dialog = sheet.dialog as BottomSheetDialog
        assertTrue(dialog.isShowing)
        assertEquals(BottomSheetBehavior.STATE_EXPANDED, dialog.behavior.state)
        assertTrue(dialog.behavior.skipCollapsed)
        assertTrue(ShareSheetRobot(sheet).isShown(ShareRow.COLLABORATE))
    }

    @Test
    fun unpublishedNoteOffersPublish() {
        val robot = ShareSheetRobot(show(note(published = false)))

        assertEquals(
            listOf(ShareRow.COLLABORATE, ShareRow.PUBLISH, ShareRow.WORDPRESS, ShareRow.OTHER),
            robot.rows(),
        )
        assertNull(robot.publishedUrl)
    }

    @Test
    fun publishedNoteOffersUnpublishAndItsLink() {
        val publishedNote = note(published = true)
        val robot = ShareSheetRobot(show(publishedNote))

        assertEquals(
            listOf(
                ShareRow.COPY_LINK,
                ShareRow.OPEN_LINK,
                ShareRow.COLLABORATE,
                ShareRow.UNPUBLISH,
                ShareRow.WORDPRESS,
                ShareRow.OTHER,
            ),
            robot.rows(),
        )
        assertEquals(publishedNote.publishedUrl, robot.publishedUrl)
    }

    @Test
    fun talkBackGetsAButtonForEachRowAHeadingForTheLinkAndANameForTheOpenButton() {
        val robot = ShareSheetRobot(show(note(published = true)))

        robot.rows().forEach { assertTrue("$it has no button role", robot.isButton(it)) }
        assertEquals(listOf(activity.getString(R.string.published_link)), robot.headings())
        assertEquals(activity.getString(R.string.open_published_link), robot.description(ShareRow.OPEN_LINK))
    }

    @Test
    fun copyLinkCopiesPublishedUrlReportsItAndDismisses() {
        val publishedNote = note(published = true)
        val sheet = show(publishedNote)

        ShareSheetRobot(sheet).tap(ShareRow.COPY_LINK)
        ScreenshotHarness.settle()

        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(publishedNote.publishedUrl, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(listOf("${ShareBottomSheetDialog.ACTION_COPY_LINK}:true"), events)
        assertFalse(sheet.isAdded)
    }

    @Test
    fun openLinkLaunchesBrowserWithPublishedUrlAndDismisses() {
        val publishedNote = note(published = true)
        val browserResolveInfo = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.example.browser"
                name = "com.example.browser.BrowserActivity"
            }
        }
        @Suppress("DEPRECATION")
        shadowOf(activity.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.simperium_url))),
            browserResolveInfo
        )

        val sheet = show(publishedNote)
        ShareSheetRobot(sheet).tap(ShareRow.OPEN_LINK)
        ScreenshotHarness.settle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, startedIntent?.action)
        assertEquals(Uri.parse(publishedNote.publishedUrl), startedIntent?.data)
        assertFalse(sheet.isAdded)
    }

    @Test
    fun reusingSheetFromPublishedToUnpublishedHidesPublishedLinkContainer() {
        val sheet = show(note(published = true))
        assertNotNull(ShareSheetRobot(sheet).publishedUrl)
        sheet.dismiss()
        ScreenshotHarness.settle()

        sheet.show(activity.supportFragmentManager, note(published = false))
        ScreenshotHarness.settle()

        val robot = ShareSheetRobot(sheet)
        assertNull(robot.publishedUrl)
        assertTrue(robot.isShown(ShareRow.PUBLISH))
        assertFalse(robot.isShown(ShareRow.UNPUBLISH))
    }

    @Test
    fun collaborateAndWordPressReachTheirCallbacksAndKeepTheSheet() {
        val sheet = show(note(published = false))

        ShareSheetRobot(sheet).tap(ShareRow.COLLABORATE)
        ShareSheetRobot(sheet).tap(ShareRow.WORDPRESS)
        ScreenshotHarness.settle()

        assertEquals(
            listOf(ShareBottomSheetDialog.ACTION_COLLABORATE, ShareBottomSheetDialog.ACTION_WORDPRESS_POST),
            events,
        )
        assertTrue(sheet.dialog!!.isShowing)
    }

    @Test
    fun publishAndUnpublishReachTheirCallbacksWhenOnline() {
        val connectivity = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, capabilities)

        val sheet = show(note(published = false))

        ShareSheetRobot(sheet).tap(ShareRow.PUBLISH)
        sheet.updatePublishedState(isPublished = true, publishedUrl = "http://simp.ly/p/abc123")
        ShareSheetRobot(sheet).tap(ShareRow.UNPUBLISH)
        ScreenshotHarness.settle()

        assertEquals(
            listOf(ShareBottomSheetDialog.ACTION_PUBLISH, ShareBottomSheetDialog.ACTION_UNPUBLISH),
            events,
        )
        assertNull(ShadowToast.getLatestToast())
        assertTrue(sheet.dialog!!.isShowing)
    }

    @Test
    fun publishAndUnpublishToastInsteadWhenOffline() {
        val sheet = show(note(published = false))
        shadowOf(connectivity()).setNetworkCapabilities(connectivity().activeNetwork, null)

        ShareSheetRobot(sheet).tap(ShareRow.PUBLISH)
        assertEquals(activity.getString(R.string.error_network_required), ShadowToast.getTextOfLatestToast())
        ShadowToast.reset()
        sheet.updatePublishedState(isPublished = true, publishedUrl = "http://simp.ly/p/abc123")
        ShareSheetRobot(sheet).tap(ShareRow.UNPUBLISH)
        ScreenshotHarness.settle()

        assertEquals(activity.getString(R.string.error_network_required), ShadowToast.getTextOfLatestToast())
        assertEquals(emptyList<String>(), events)
        assertTrue(sheet.dialog!!.isShowing)
    }

    @Test
    fun otherReachesItsCallbackThenDismissesTheSheetWithoutTheDismissCallback() {
        val sheet = show(note(published = false))

        ShareSheetRobot(sheet).tap(ShareRow.OTHER)
        ScreenshotHarness.settle()

        assertEquals(listOf(ShareBottomSheetDialog.ACTION_OTHER), events)
        assertFalse(sheet.isAdded)
        assertNull(activity.supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG))
    }

    @Test
    fun dismissingTheDialogItselfReachesTheDismissCallback() {
        val sheet = show(note(published = false))

        sheet.dialog!!.dismiss()
        ScreenshotHarness.settle()

        assertEquals(listOf(ShareBottomSheetDialog.ACTION_DISMISSED), events)
    }

    // DialogFragment.dismiss() clears the dialog's dismiss listener before dismissing it.
    @Test
    fun dismissingTheFragmentSkipsTheDismissCallback() {
        val sheet = show(note(published = false))

        sheet.dismiss()
        ScreenshotHarness.settle()

        assertEquals(emptyList<String>(), events)
        assertFalse(sheet.isAdded)
    }

    @Test
    fun theSheetIsReusableAcrossShows() {
        val sheet = show(note(published = false))
        sheet.dismiss()
        ScreenshotHarness.settle()

        sheet.show(activity.supportFragmentManager, note(published = true))
        ScreenshotHarness.settle()

        assertTrue(sheet.dialog!!.isShowing)
        assertFalse(ShareSheetRobot(sheet).isShown(ShareRow.PUBLISH))
        assertTrue(ShareSheetRobot(sheet).isShown(ShareRow.UNPUBLISH))
    }

    @Test
    fun survivesActivityRecreationAndDeliversActionToRecreatedListener() {
        val original = show(note(published = true))

        scenario.recreate()
        ScreenshotHarness.settle()

        scenario.onActivity { recreatedActivity ->
            val recreatedHost = recreatedActivity.supportFragmentManager.findFragmentByTag("share-host")!!
            registerResultListener(recreatedActivity, recreatedHost)
            val recreatedSheet = recreatedActivity.supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG)
                as? ShareBottomSheetDialog
            assertNotNull(recreatedSheet)
            assertNotSame(original, recreatedSheet)
            val robot = ShareSheetRobot(recreatedSheet!!)
            assertFalse(robot.isShown(ShareRow.PUBLISH))
            assertTrue(robot.isShown(ShareRow.UNPUBLISH))
            assertEquals(note(published = true).publishedUrl, robot.publishedUrl)

            robot.tap(ShareRow.COLLABORATE)
        }
        ScreenshotHarness.settle()

        assertEquals(listOf(ShareBottomSheetDialog.ACTION_COLLABORATE), events)
    }

    private fun connectivity(): ConnectivityManager = ApplicationProvider.getApplicationContext<Context>()
        .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @Test
    fun showsNothingWhenNoteIsNull() {
        val sheet = ShareBottomSheetDialog()

        sheet.show(activity.supportFragmentManager, null as Note?)
        ScreenshotHarness.settle()

        assertNull(activity.supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG))
        assertFalse(sheet.isAdded)
    }

    @Test
    fun showsNothingWhenFragmentManagerStateIsSaved() {
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        val sheet = ShareBottomSheetDialog()

        sheet.show(activity.supportFragmentManager, note(published = false))
        ScreenshotHarness.settle()

        assertNull(activity.supportFragmentManager.findFragmentByTag(ShareBottomSheetDialog.TAG))
        assertFalse(sheet.isAdded)
    }

    @Test
    fun duplicateShowWhileAlreadyAddedDoesNotCrash() {
        val sheet = show(note(published = false))

        sheet.show(activity.supportFragmentManager, note(published = true))
        ScreenshotHarness.settle()

        assertTrue(sheet.isAdded)
        assertTrue(sheet.dialog!!.isShowing)
    }

    private fun show(note: Note): ShareBottomSheetDialog {
        val sheet = ShareBottomSheetDialog()
        sheet.show(activity.supportFragmentManager, note)
        ScreenshotHarness.settle()
        return sheet
    }

    private fun registerResultListener(targetActivity: FragmentActivity, owner: Fragment) {
        targetActivity.supportFragmentManager.setFragmentResultListener(
            ShareBottomSheetDialog.REQUEST_KEY,
            owner,
        ) { _, bundle ->
            bundle.getString(ShareBottomSheetDialog.RESULT_ACTION)?.let { action ->
                events += if (action == ShareBottomSheetDialog.ACTION_COPY_LINK) {
                    "$action:${bundle.getBoolean(ShareBottomSheetDialog.RESULT_COPIED)}"
                } else {
                    action
                }
            }
        }
    }

    private fun note(published: Boolean): Note = Note("share-note").apply {
        content = "Shared note"
        if (published) {
            setProperty(Note.PUBLISH_URL_PROPERTY, "abc123")
            isPublished = true
        }
    }
}
