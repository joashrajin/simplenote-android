package com.automattic.simplenote.integration

import android.app.Activity
import android.os.SystemClock
import android.view.View
import androidx.annotation.IdRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.ActivityResultMatchers.hasResultCode
import androidx.test.espresso.matcher.ViewMatchers.assertThat
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.filters.MediumTest
import androidx.test.internal.runner.junit4.AndroidJUnit4ClassRunner
import com.automattic.simplenote.AddTagActivity
import com.automattic.simplenote.BaseUITest
import com.automattic.simplenote.R
import com.automattic.simplenote.utils.hasTextInputLayoutErrorText
import dagger.hilt.android.testing.HiltAndroidTest
import org.hamcrest.CoreMatchers.not
import org.hamcrest.Matcher
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@HiltAndroidTest
@RunWith(AndroidJUnit4ClassRunner::class)
@MediumTest
class AddTagActivityTest : BaseUITest() {

    @Test
    fun addNewValidTag() {
        assertEquals(tagsBucket.count(), 0)

        val activityScenario = ActivityScenario.launch(AddTagActivity::class.java)

        onView(withId(R.id.button_positive)).check(matches(not(isEnabled())))
        onView(withId(R.id.tag_input)).perform(replaceText("tag1"))
        waitForView(R.id.button_positive, isEnabled())
        dismissKeyboard(activityScenario)
        onView(withId(R.id.button_positive)).perform(click())

        waitUntil { assertEquals(tagsBucket.count(), 1) }
    }

    @Test
    fun addTagAlreadyExists() {
        createTag("tag1")
        assertEquals(tagsBucket.count(), 1)

        ActivityScenario.launch(AddTagActivity::class.java)

        onView(withId(R.id.button_positive)).check(matches(not(isEnabled())))

        onView(withId(R.id.tag_input)).perform(replaceText("tag1"))
        waitForView(R.id.button_positive, not(isEnabled()))

        val existsMessage = getResourceString(R.string.tag_error_exists)
        waitForView(R.id.tag_layout, hasTextInputLayoutErrorText(existsMessage))

        assertEquals(tagsBucket.count(), 1)
    }

    @Test
    fun addTagTooLong() {
        ActivityScenario.launch(AddTagActivity::class.java)

        onView(withId(R.id.button_positive)).check(matches(not(isEnabled())))

        val newTag = getRandomString(257)
        onView(withId(R.id.tag_input)).perform(replaceText(newTag))
        waitForView(R.id.button_positive, not(isEnabled()))

        val tooLongMessage = getResourceString(R.string.tag_error_length)
        waitForView(R.id.tag_layout, hasTextInputLayoutErrorText(tooLongMessage))

        assertEquals(tagsBucket.count(), 0)
    }

    @Test
    fun addTagWithSpace() {
        assertEquals(tagsBucket.count(), 0)

        ActivityScenario.launchActivityForResult(AddTagActivity::class.java).use { activityScenario ->
            onView(withId(R.id.button_positive)).check(matches(not(isEnabled())))

            onView(withId(R.id.tag_input)).perform(replaceText("tag 3"))
            waitForView(R.id.button_positive, not(isEnabled()))

            val spaceMessage = getResourceString(R.string.tag_error_spaces)
            waitForView(R.id.tag_layout, hasTextInputLayoutErrorText(spaceMessage))
            dismissKeyboard(activityScenario)
            onView(withId(R.id.button_negative)).perform(click())
            assertThat(activityScenario.result, hasResultCode(Activity.RESULT_CANCELED))
        }

        assertEquals(tagsBucket.count(), 0)
    }

    @Test
    fun addTagEmpty() {
        assertEquals(tagsBucket.count(), 0)

        ActivityScenario.launchActivityForResult(AddTagActivity::class.java).use { activityScenario ->
            onView(withId(R.id.button_positive)).check(matches(not(isEnabled())))

            onView(withId(R.id.tag_input)).perform(replaceText("tag1"))
            waitForView(R.id.button_positive, isEnabled())

            onView(withId(R.id.tag_input)).perform(replaceText(""))
            waitForView(R.id.button_positive, not(isEnabled()))

            val spaceMessage = getResourceString(R.string.tag_error_empty)
            waitForView(R.id.tag_layout, hasTextInputLayoutErrorText(spaceMessage))
            dismissKeyboard(activityScenario)
            onView(withId(R.id.button_negative)).perform(click())
            assertThat(activityScenario.result, hasResultCode(Activity.RESULT_CANCELED))
        }

        assertEquals(tagsBucket.count(), 0)
    }

    @Test
    fun addTagCancel() {
        assertEquals(tagsBucket.count(), 0)

        ActivityScenario.launchActivityForResult(AddTagActivity::class.java).use { activityScenario ->
            onView(withId(R.id.button_positive)).check(matches(not(isEnabled())))

            onView(withId(R.id.tag_input)).perform(replaceText("tag"))
            waitForView(R.id.button_positive, isEnabled())
            dismissKeyboard(activityScenario)
            onView(withId(R.id.button_negative)).perform(click())

            assertThat(activityScenario.result, hasResultCode(Activity.RESULT_CANCELED))
        }

        assertEquals(tagsBucket.count(), 0)
    }

    @Test
    fun addSecondValidTag() {
        createTag("tag5")
        assertEquals(tagsBucket.count(), 1)

        ActivityScenario.launchActivityForResult(AddTagActivity::class.java).use { activityScenario ->
            onView(withId(R.id.button_positive)).check(matches(not(isEnabled())))

            onView(withId(R.id.tag_input)).perform(replaceText("tag6"))
            waitForView(R.id.button_positive, isEnabled())
            dismissKeyboard(activityScenario)
            onView(withId(R.id.button_positive)).perform(click())
            assertThat(activityScenario.result, hasResultCode(Activity.RESULT_OK))
        }

        assertEquals(tagsBucket.count(), 2)
    }

    // A name is looked up off the main thread, which Espresso doesn't wait for.
    private fun waitForView(@IdRes id: Int, matcher: Matcher<View>) =
        waitUntil { onView(withId(id)).check(matches(matcher)) }

    private fun waitUntil(assertion: () -> Unit) {
        val deadline = SystemClock.uptimeMillis() + LOOKUP_TIMEOUT_MILLIS
        while (true) {
            try {
                return assertion()
            } catch (error: Throwable) {
                if (SystemClock.uptimeMillis() >= deadline) throw error
                SystemClock.sleep(POLL_INTERVAL_MILLIS)
            }
        }
    }

    // The activity shows the keyboard shortly after it starts, which moves the dialog. A tap on a button while it
    // moves can land on the keyboard or outside the dialog, so wait for the keyboard and put it away first.
    private fun dismissKeyboard(activityScenario: ActivityScenario<*>) {
        // A device with a hardware keyboard shows none, so neither wait fails the test.
        waitForKeyboard(activityScenario, isVisible = true)
        closeSoftKeyboard()
        waitForKeyboard(activityScenario, isVisible = false)
    }

    private fun waitForKeyboard(activityScenario: ActivityScenario<*>, isVisible: Boolean) {
        val deadline = SystemClock.uptimeMillis() + KEYBOARD_TIMEOUT_MILLIS
        var isShown = !isVisible

        while (isShown != isVisible && SystemClock.uptimeMillis() < deadline) {
            activityScenario.onActivity { activity ->
                isShown = ViewCompat.getRootWindowInsets(activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            SystemClock.sleep(POLL_INTERVAL_MILLIS)
        }
    }

    private companion object {
        const val LOOKUP_TIMEOUT_MILLIS = 10_000L
        const val KEYBOARD_TIMEOUT_MILLIS = 5_000L
        const val POLL_INTERVAL_MILLIS = 50L
    }
}
