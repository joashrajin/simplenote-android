package com.automattic.simplenote

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Build
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.analytics.AnalyticsTracker.Stat
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.WidgetUtils
import com.simperium.client.User
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.Serializable

/**
 * A widget keeps the click extras of the build that drew it until it is drawn again. 2.40 was minified without keeping
 * the name of the Stat class those extras hold, so a newer build can't read them. Android 12 and older then fail on the
 * first read of any extra, and lose the ones stored after the click. Newer versions fail on the click alone.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [23, 29, 35])
class UnreadableWidgetClickTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun signIn() {
        // The widget setup screens close before they read their extras when signed out.
        val signedInUser = mock<User> { on { status } doReturn User.Status.AUTHORIZED }
        ScreenshotDataOverrides.simperium = mock { on { user } doReturn signedInUser }
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
    }

    @After
    fun tearDown() {
        ScreenshotDataOverrides.simperium = null
    }

    @Test
    fun anUnreadableClickIsDropped() {
        for (key in CLICK_KEYS) {
            val unguarded = delivered(editorTap(key))
            assertThrows(RuntimeException::class.java) { readClick(unguarded, key) }

            val intent = delivered(editorTap(key))
            assertTrue(WidgetUtils.dropUnreadableWidgetClicks(intent))

            CLICK_KEYS.forEach { assertFalse(intent.hasExtra(it)) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                assertEquals(NOTE_KEY, intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
            }
        }
    }

    @Test
    fun aReadableClickIsKept() {
        for (key in CLICK_KEYS) {
            val intent = delivered(editorTap(key), javaClass.classLoader)

            assertFalse(WidgetUtils.dropUnreadableWidgetClicks(intent))

            assertEquals(CLICK, readClick(intent, key))
            assertEquals(NOTE_KEY, intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        }
    }

    @Test
    fun theEditorOpensTheNoteOrTheNoteList() {
        for (key in CLICK_KEYS) {
            val activity = Robolectric
                .buildActivity(NoteEditorActivity::class.java, delivered(editorTap(key)))
                .create()
                .get()

            // Without its note, the editor has nothing to show.
            if (activity.intent.hasExtra(NoteEditorFragment.ARG_ITEM_ID)) {
                assertFalse(activity.isFinishing)
                assertNull(shadowOf(activity).nextStartedActivity)
            } else {
                assertTrue(Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
                assertTrue(activity.isFinishing)
                assertTrue(
                    shadowOf(activity).nextStartedActivity.component!!.className.contains("NotesActivity")
                )
            }
        }
    }

    @Test
    fun theNoteListOpens() {
        for (key in CLICK_KEYS) {
            val tap = Intent(ApplicationProvider.getApplicationContext(), NotesActivity::class.java)
                .putExtra(key, CLICK)

            val controller = Robolectric.buildActivity(NotesActivity::class.java, delivered(tap))
                .create().start().resume()
            assertFalse(controller.get().isFinishing)

            controller.newIntent(delivered(tap))
            assertFalse(controller.get().isFinishing)
        }
    }

    @Test
    fun theWidgetSetupScreensOpen() {
        val screens = listOf(NoteWidgetDarkConfigureActivity::class.java, NoteWidgetLightConfigureActivity::class.java)
        for (screen in screens) {
            val tap = Intent(ApplicationProvider.getApplicationContext(), screen)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 1)
                .putExtra(WidgetUtils.KEY_WIDGET_CLICK, CLICK)

            val activity = Robolectric.buildActivity(screen, delivered(tap)).create().get()

            // Without the widget's id there is nothing to set up.
            assertEquals(!activity.intent.hasExtra(AppWidgetManager.EXTRA_APPWIDGET_ID), activity.isFinishing)
        }
    }

    private fun editorTap(key: String): Intent =
        Intent(ApplicationProvider.getApplicationContext(), NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, NOTE_KEY)
            .putExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, true)
            .putExtra(key, CLICK)

    @Suppress("DEPRECATION")
    private fun readClick(intent: Intent, key: String): Serializable? = intent.getSerializableExtra(key)

    /** The intent as the system hands it to the activity: its extras are still packed. */
    private fun delivered(intent: Intent, loader: ClassLoader? = loaderWithoutClick): Intent {
        val parcel = Parcel.obtain()
        try {
            intent.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            return Intent.CREATOR.createFromParcel(parcel).apply { setExtrasClassLoader(loader) }
        } finally {
            parcel.recycle()
        }
    }

    /** Stands in for the build that doesn't have the class the widget's click was written with. */
    private val loaderWithoutClick = object : ClassLoader(javaClass.classLoader) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name == Stat::class.java.name) {
                throw ClassNotFoundException(name)
            }

            return super.loadClass(name, resolve)
        }
    }

    companion object {
        private const val NOTE_KEY = "widget-note"
        private val CLICK = Stat.NOTE_WIDGET_NOTE_TAPPED
        private val CLICK_KEYS = listOf(WidgetUtils.KEY_WIDGET_CLICK, WidgetUtils.KEY_LIST_WIDGET_CLICK)
    }
}
