package com.automattic.simplenote

import android.content.Context
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.view.menu.MenuItemImpl
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.FullScreenDialogFragment.FullScreenDialogContent
import com.automattic.simplenote.FullScreenDialogFragment.FullScreenDialogController
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Characterization tests pinning the JVM-observable behavior of [FullScreenDialogFragment]: builder
 * validation and setter overloads, toolbar title/subtitle/action wiring, back-stack entry ownership
 * on show/dismiss, and the confirm/dismiss listener and content-consumption flows.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class FullScreenDialogFragmentUnitTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var scenario: ActivityScenario<HiltTestActivity>

    @Before
    fun setUp() {
        TestContentFragment.reset()
        scenario = ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false)
    }

    @After
    fun tearDown() {
        scenario.close()
    }

    @Test
    fun tagIsTheClassName() {
        assertEquals("FullScreenDialogFragment", FullScreenDialogFragment.TAG)
    }

    @Test
    fun builderRejectsContentThatDoesNotImplementTheContentInterface() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertThrows(IllegalArgumentException::class.java) {
            FullScreenDialogFragment.Builder(context)
                .setContent(PlainFragment::class.java, null)
        }
    }

    @Test
    fun defaultsProduceEmptyTitleSubtitleAndNoAction() {
        val toolbar = showDialog().toolbar()
        assertEquals("", toolbar.title)
        assertEquals("", toolbar.subtitle)
        assertEquals(0, toolbar.menu.size())
    }

    @Test
    fun stringSettersApplyTitleSubtitleAndAction() {
        val dialog = showDialog {
            setTitle("The title")
            setSubtitle("The subtitle")
            setAction("The action")
        }
        val toolbar = dialog.toolbar()
        assertEquals("The title", toolbar.title)
        assertEquals("The subtitle", toolbar.subtitle)
        assertEquals(1, toolbar.menu.size())
        assertEquals("The action", toolbar.menu.getItem(0).title)
    }

    @Test
    fun resourceSettersResolveTextFromTheContext() {
        val dialog = showDialog {
            setTitle(R.string.cancel)
            setSubtitle(R.string.delete)
            setAction(R.string.save)
        }
        val context = dialog.requireContext()
        val toolbar = dialog.toolbar()
        assertEquals(context.getString(R.string.cancel), toolbar.title)
        assertEquals(context.getString(R.string.delete), toolbar.subtitle)
        assertEquals(context.getString(R.string.save), toolbar.menu.getItem(0).title)
    }

    @Test
    fun toolbarElevationDefaultsToTheElevationToolbarDimension() {
        val dialog = showDialog()
        val expected = dialog.requireContext().resources.getDimension(R.dimen.elevation_toolbar)
        assertEquals(expected, dialog.toolbar().elevation, 0f)
    }

    @Test
    fun toolbarElevationCanBeOverriddenWithAFloat() {
        val dialog = showDialog { setToolbarElevation(9f) }
        assertEquals(9f, dialog.toolbar().elevation, 0f)
    }

    @Test
    fun zeroDimensionElevationResetsTheElevation() {
        val dialog = showDialog { setToolbarElevation(0) }
        assertEquals(0f, dialog.toolbar().elevation, 0f)
    }

    @Test
    fun showAddsABackStackEntryAndDismissPopsItAndNotifiesTheListener() {
        var dismissCount = 0
        lateinit var dialog: FullScreenDialogFragment
        scenario.onActivity { activity ->
            dialog = newDialog(activity) {
                setOnDismissListener { dismissCount++ }
                setHideActivityBar(true)
            }
            dialog.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
            activity.supportFragmentManager.executePendingTransactions()
            assertEquals(1, activity.supportFragmentManager.backStackEntryCount)
        }
        ScreenshotHarness.settle()
        scenario.onActivity { activity ->
            dialog.dismiss()
            activity.supportFragmentManager.executePendingTransactions()
            assertFalse(dialog.isAdded)
            assertEquals(0, activity.supportFragmentManager.backStackEntryCount)
            assertEquals(1, dismissCount)
        }
        ScreenshotHarness.settle()
    }

    @Test
    fun dismissingTheTopDialogLeavesTheDialogBelowOnTheBackStack() {
        lateinit var first: FullScreenDialogFragment
        lateinit var second: FullScreenDialogFragment
        scenario.onActivity { activity ->
            first = newDialog(activity)
            second = newDialog(activity)
            first.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
            activity.supportFragmentManager.executePendingTransactions()
            second.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
            activity.supportFragmentManager.executePendingTransactions()
            assertEquals(2, activity.supportFragmentManager.backStackEntryCount)

            second.dismiss()
            activity.supportFragmentManager.executePendingTransactions()
            assertFalse(second.isAdded)
            assertTrue(first.isAdded)
            assertEquals(1, activity.supportFragmentManager.backStackEntryCount)
        }
        ScreenshotHarness.settle()
    }

    @Test
    fun contentReceivesTheControllerInViewCreated() {
        showDialog()
        assertEquals(1, TestContentFragment.onViewCreatedCount)
        assertNotNull(TestContentFragment.capturedController)
    }

    @Test
    fun controllerConfirmDeliversTheResultAndDismisses() {
        val result = Bundle()
        var confirmCount = 0
        var received: Bundle? = null
        lateinit var dialog: FullScreenDialogFragment
        scenario.onActivity { activity ->
            dialog = newDialog(activity) { setOnConfirmListener { bundle -> confirmCount++; received = bundle } }
            dialog.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
            activity.supportFragmentManager.executePendingTransactions()
        }
        ScreenshotHarness.settle()
        scenario.onActivity { activity ->
            TestContentFragment.capturedController!!.confirm(result)
            activity.supportFragmentManager.executePendingTransactions()
            assertEquals(1, confirmCount)
            assertSame(result, received)
            assertFalse(dialog.isAdded)
            assertEquals(0, activity.supportFragmentManager.backStackEntryCount)
        }
        ScreenshotHarness.settle()
    }

    @Test
    fun actionMenuClickConfirmsWithANullResultWhenContentDoesNotConsume() {
        var confirmCount = 0
        var received: Bundle? = null
        lateinit var dialog: FullScreenDialogFragment
        scenario.onActivity { activity ->
            dialog = newDialog(activity) {
                setAction("The action")
                setOnConfirmListener { bundle -> confirmCount++; received = bundle }
            }
            dialog.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
            activity.supportFragmentManager.executePendingTransactions()
        }
        ScreenshotHarness.settle()
        clickActionMenuItem(dialog)
        ScreenshotHarness.settle()
        scenario.onActivity { activity ->
            assertEquals(1, TestContentFragment.confirmClickCount)
            assertEquals(1, confirmCount)
            assertNull(received)
            assertFalse(dialog.isAdded)
            assertEquals(0, activity.supportFragmentManager.backStackEntryCount)
        }
    }

    @Test
    fun consumedConfirmClickLeavesTheDialogOpen() {
        TestContentFragment.confirmConsumed = true
        var confirmCount = 0
        lateinit var dialog: FullScreenDialogFragment
        scenario.onActivity { activity ->
            dialog = newDialog(activity) {
                setAction("The action")
                setOnConfirmListener { confirmCount++ }
            }
            dialog.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
            activity.supportFragmentManager.executePendingTransactions()
        }
        ScreenshotHarness.settle()
        clickActionMenuItem(dialog)
        ScreenshotHarness.settle()
        scenario.onActivity { activity ->
            assertEquals(1, TestContentFragment.confirmClickCount)
            assertEquals(0, confirmCount)
            assertTrue(dialog.isAdded)
            assertEquals(1, activity.supportFragmentManager.backStackEntryCount)
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun onBackPressedDismissesWhenContentDoesNotConsume() {
        var dismissCount = 0
        lateinit var dialog: FullScreenDialogFragment
        scenario.onActivity { activity ->
            dialog = newDialog(activity) { setOnDismissListener { dismissCount++ } }
            dialog.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
            activity.supportFragmentManager.executePendingTransactions()
        }
        ScreenshotHarness.settle()
        scenario.onActivity { activity ->
            dialog.onBackPressed()
            activity.supportFragmentManager.executePendingTransactions()
            assertFalse(dialog.isAdded)
            assertEquals(1, dismissCount)
        }
        ScreenshotHarness.settle()
    }

    @Suppress("DEPRECATION")
    @Test
    fun consumedDismissClickLeavesTheDialogOpen() {
        TestContentFragment.dismissConsumed = true
        var dismissCount = 0
        lateinit var dialog: FullScreenDialogFragment
        scenario.onActivity { activity ->
            dialog = newDialog(activity) { setOnDismissListener { dismissCount++ } }
            dialog.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
            activity.supportFragmentManager.executePendingTransactions()
        }
        ScreenshotHarness.settle()
        scenario.onActivity {
            dialog.onBackPressed()
            assertEquals(1, TestContentFragment.dismissClickCount)
            assertTrue(dialog.isAdded)
            assertEquals(0, dismissCount)
        }
        ScreenshotHarness.settle()
    }

    @Test
    fun recreatingTheActivityRestoresTheContentFragmentExactlyOnce() {
        showDialog()
        scenario.recreate()
        ScreenshotHarness.settle()
        scenario.onActivity { activity ->
            val restored = activity.supportFragmentManager.findFragmentByTag(FullScreenDialogFragment.TAG)
            assertTrue(restored is FullScreenDialogFragment)
            val dialog = restored as FullScreenDialogFragment
            val content = dialog.childFragmentManager.findFragmentById(R.id.full_screen_dialog_fragment_content)
            assertNotNull(content)
            assertSame(content, dialog.content)
            assertEquals(1, dialog.childFragmentManager.fragments.size)
        }
    }

    @Test
    fun getContentReturnsTheChildContentFragment() {
        val dialog = showDialog()
        val content = dialog.childFragmentManager.findFragmentById(R.id.full_screen_dialog_fragment_content)
        assertNotNull(content)
        assertSame(content, dialog.content)
    }

    @Test
    fun contentFragmentReceivesTheArgumentsFromTheBuilder() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val contentArguments = Bundle().apply { putString(TestContentFragment.ARG_KEY, "The value") }
        val dialog = FullScreenDialogFragment.Builder(context)
            .setContent(TestContentFragment::class.java, contentArguments)
            .build()
        val content = dialog.content
        assertNotNull(content)
        assertEquals("The value", content!!.arguments?.getString(TestContentFragment.ARG_KEY))
    }

    // The Splash theme only keeps its drawable windowBackground below API 31, where the v31
    // override empties it (Android 12+ draws its own splash screen).
    @Test
    @Config(sdk = [30])
    fun themedBackgroundIsAppliedWhenWindowBackgroundIsADrawable() {
        lateinit var dialog: FullScreenDialogFragment
        scenario.onActivity { activity ->
            activity.setTheme(R.style.Theme_Simplestyle_Splash)
            dialog = newDialog(activity)
            dialog.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
            activity.supportFragmentManager.executePendingTransactions()
        }
        ScreenshotHarness.settle()
        val background = dialog.requireView().background
        assertNotNull(background)
        assertTrue("Unexpected background: $background", background is LayerDrawable)
    }

    @Test
    fun setSubtitleUpdatesTheVisibleToolbar() {
        val dialog = showDialog()
        dialog.setSubtitle("Updated")
        assertEquals("Updated", dialog.toolbar().subtitle)
        dialog.setSubtitle(R.string.delete)
        assertEquals("Delete", dialog.toolbar().subtitle)
    }

    private fun newDialog(
        activity: HiltTestActivity,
        configure: FullScreenDialogFragment.Builder.() -> Unit = {},
    ): FullScreenDialogFragment =
        FullScreenDialogFragment.Builder(activity)
            .setContent(TestContentFragment::class.java, null)
            .apply(configure)
            .build()

    private fun showDialog(configure: FullScreenDialogFragment.Builder.() -> Unit = {}): FullScreenDialogFragment {
        lateinit var dialog: FullScreenDialogFragment
        scenario.onActivity { activity ->
            dialog = newDialog(activity, configure)
            dialog.show(activity.supportFragmentManager, FullScreenDialogFragment.TAG)
            activity.supportFragmentManager.executePendingTransactions()
        }
        ScreenshotHarness.settle()
        return dialog
    }

    private fun clickActionMenuItem(dialog: FullScreenDialogFragment) {
        (dialog.toolbar().menu.getItem(0) as MenuItemImpl).invoke()
    }

    private fun FullScreenDialogFragment.toolbar(): Toolbar =
        requireView().findViewById(R.id.full_screen_dialog_fragment_toolbar)

    class PlainFragment : Fragment()

    class TestContentFragment : Fragment(), FullScreenDialogContent {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
            View(requireContext())

        override fun onConfirmClicked(controller: FullScreenDialogController): Boolean {
            confirmClickCount++
            return confirmConsumed
        }

        override fun onDismissClicked(controller: FullScreenDialogController): Boolean {
            dismissClickCount++
            return dismissConsumed
        }

        override fun onViewCreated(controller: FullScreenDialogController) {
            onViewCreatedCount++
            capturedController = controller
        }

        companion object {
            const val ARG_KEY = "ARG_KEY"

            var confirmConsumed = false
            var dismissConsumed = false
            var confirmClickCount = 0
            var dismissClickCount = 0
            var onViewCreatedCount = 0
            var capturedController: FullScreenDialogController? = null

            fun reset() {
                confirmConsumed = false
                dismissConsumed = false
                confirmClickCount = 0
                dismissClickCount = 0
                onViewCreatedCount = 0
                capturedController = null
            }
        }
    }
}
