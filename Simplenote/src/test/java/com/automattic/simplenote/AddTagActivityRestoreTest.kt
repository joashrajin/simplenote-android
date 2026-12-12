package com.automattic.simplenote

import android.os.Bundle
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.android.material.textfield.TextInputLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Add Tag must keep what the user typed, and keep Save enabled for a valid tag, when it is
 * recreated after a configuration change and when it is restored after the process was killed.
 * Only the first open starts the screen: it disables Save until a tag is typed and shows the
 * keyboard. The production Simplenote application runs, because the screen checks the tag name
 * against the application's tags and notes buckets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AddTagActivityRestoreTest {
    private val controllers = mutableListOf<ActivityController<AddTagActivity>>()

    @Before
    fun setUp() {
        // The application cancels its sync worker when an activity resumes.
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext<Simplenote>())
    }

    @After
    fun tearDown() {
        controllers.forEach { controller -> runCatching { controller.pause().stop().destroy() } }
    }

    @Test
    fun firstOpenDisablesSaveUntilATagIsTyped() {
        val controller = open()

        assertFalse(controller.saveButton().isEnabled)

        controller.tagInput().setText(TAG_NAME)
        idle()

        assertTrue(controller.saveButton().isEnabled)
    }

    @Test
    fun recreationKeepsTypedTagAndSave() {
        val controller = open()
        controller.tagInput().setText(TAG_NAME)
        idle()

        controller.recreate()
        idle()

        assertTypedTagKept(controller)
    }

    @Test
    fun restoreAfterProcessDeathKeepsTypedTagAndSave() {
        val first = open()
        first.tagInput().setText(TAG_NAME)
        idle()

        // Process death: the activity saves its state and is destroyed without a configuration change,
        // so its ViewModel is cleared. A new activity is then created from the saved state alone.
        val savedState = Bundle()
        first.pause().saveInstanceState(savedState).stop().destroy()
        controllers.remove(first)
        idle()

        val restored = Robolectric.buildActivity(AddTagActivity::class.java).setup(savedState)
        controllers.add(restored)
        idle()

        assertTypedTagKept(restored)
    }

    @Test
    fun restoreAfterProcessDeathWithEmptyInputKeepsSaveDisabled() {
        val first = open()

        val savedState = Bundle()
        first.pause().saveInstanceState(savedState).stop().destroy()
        controllers.remove(first)
        idle()

        val restored = Robolectric.buildActivity(AddTagActivity::class.java).setup(savedState)
        controllers.add(restored)
        idle()

        assertEquals("", restored.tagInput().text.toString())
        assertFalse(restored.saveButton().isEnabled)
    }

    private fun open(): ActivityController<AddTagActivity> {
        val controller = Robolectric.buildActivity(AddTagActivity::class.java).setup()
        controllers.add(controller)
        idle()
        return controller
    }

    private fun assertTypedTagKept(controller: ActivityController<AddTagActivity>) {
        assertEquals(TAG_NAME, controller.tagInput().text.toString())
        assertNull(controller.get().findViewById<TextInputLayout>(R.id.tag_layout).error)
        assertTrue("Save should stay enabled for the restored tag", controller.saveButton().isEnabled)
    }

    private fun ActivityController<AddTagActivity>.tagInput(): EditText = get().findViewById(R.id.tag_input)

    private fun ActivityController<AddTagActivity>.saveButton(): Button = get().findViewById(R.id.button_positive)

    private fun idle() {
        // Add Tag shows the keyboard after its opening animation.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    }

    private companion object {
        const val TAG_NAME = "work"
    }
}
