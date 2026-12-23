package com.automattic.simplenote

import android.os.Looper
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.widget.Toolbar
import androidx.core.view.MenuProvider
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/**
 * showMarkdown() refreshes the options menu 400 ms after it shows the preview. By then the editor
 * may have been removed (two-pane rotation to portrait) or its activity destroyed; isDetached stays
 * false in both cases, so the refresh must check isAdded. The editor is hosted in a toolbar activity
 * whose menu preparations are counted. The production Simplenote application runs, because the
 * editor injects the application's Simperium buckets. Robolectric's Bouncy Castle refuses version 1
 * BKS key stores unless told otherwise, and the Simperium client loads one when the application starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteEditorFragmentMenuRefreshTest {
    private lateinit var controller: ActivityController<HiltTestActivity>
    private lateinit var fragment: NoteEditorFragment
    private var menuPreparations = 0

    @Before
    fun hostEditorInToolbarActivity() {
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        controller = Robolectric.buildActivity(HiltTestActivity::class.java).setup()
        val activity = controller.get()
        val toolbar = Toolbar(activity)
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(toolbar)
                addView(container)
            }
        )
        activity.setSupportActionBar(toolbar)
        activity.addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) = Unit

                override fun onPrepareMenu(menu: Menu) {
                    menuPreparations++
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean = false
            }
        )

        fragment = NoteEditorFragment()
        activity.supportFragmentManager.beginTransaction().add(container.id, fragment).commitNow()
        idle()
    }

    @After
    fun closeHost() {
        runCatching { controller.pause().stop().destroy() }
    }

    @Test
    fun delayedMenuRefreshPreparesTheMenuWhileTheEditorIsAdded() {
        assertTrue(fragment.isAdded)
        val before = menuPreparations

        runDelayedMenuRefresh()

        assertEquals(before + 1, menuPreparations)
    }

    // A removed editor kept on the back stack still has its host, so only isAdded tells it apart.
    @Test
    fun delayedMenuRefreshLeavesTheMenuAloneOnceTheEditorIsRemoved() {
        val activity = controller.get()
        val fragmentManager = activity.supportFragmentManager
        fragmentManager.beginTransaction().remove(fragment).addToBackStack(null).commit()
        fragmentManager.executePendingTransactions()
        idle()
        assertFalse(fragment.isAdded)
        assertFalse(fragment.isDetached)
        assertSame(activity, fragment.activity)
        val before = menuPreparations

        runDelayedMenuRefresh()

        assertEquals(before, menuPreparations)
    }

    @Test
    fun delayedMenuRefreshLeavesTheMenuAloneOnceTheActivityIsDestroyed() {
        controller.pause().stop().destroy()
        assertFalse(fragment.isAdded)
        assertFalse(fragment.isDetached)
        assertNull(fragment.activity)
        val before = menuPreparations

        runDelayedMenuRefresh()

        assertEquals(before, menuPreparations)
    }

    private fun runDelayedMenuRefresh() {
        ReflectionHelpers.getField<Runnable>(fragment, "mInvalidateOptionsMenuRunnable").run()
        idle()
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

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
