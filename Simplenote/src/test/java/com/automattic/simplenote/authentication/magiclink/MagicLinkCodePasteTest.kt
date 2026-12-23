package com.automattic.simplenote.authentication.magiclink

import android.widget.Button
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import com.automattic.simplenote.HiltTestActivity
import com.automattic.simplenote.R
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A login code copied out of an email often brings a space or a line break along. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [23, 35])
class MagicLinkCodePasteTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var scenario: ActivityScenario<HiltTestActivity>

    @Before
    fun setUp() {
        scenario = ScreenshotHarness.launchSettled(HiltTestActivity::class.java, AppStyle.DEFAULT, darkMode = false)
        scenario.onActivity {
            it.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, MagicLinkConfirmationFragment.newInstance("user@example.com"))
                .commitNow()
        }
        ScreenshotHarness.settle()
    }

    @After
    fun tearDown() {
        scenario.close()
    }

    @Test
    fun aCodePastedWithSpacesOrLineBreaksAroundItKeepsAllSixCharacters() {
        for (pasted in listOf(" ABC123", "ABC123 ", "\nABC123\n", "\r\n  ABC123  ", "\u00a0ABC123\u00a0")) {
            assertEntered("ABC123", pasted, isComplete = true)
        }
    }

    // Nothing but the surrounding space is new: a sentence around a code must not fill the field with a wrong one.
    @Test
    fun otherTextIsStillCutToSixBeforeItIsFiltered() {
        assertEntered("Code", "Code: ABC123", isComplete = false)
        assertEntered("aB12C3", "aB12C3D4", isComplete = true)
    }

    private fun assertEntered(expected: String, pasted: String, isComplete: Boolean) {
        scenario.onActivity {
            val field = it.findViewById<EditText>(R.id.confirmation_code_textfield)
            field.text.clear()
            field.text.insert(0, pasted)
            assertEquals(pasted, expected, field.text.toString())
            assertEquals(pasted, isComplete, it.findViewById<Button>(R.id.confirmation_code_button).isEnabled)
        }
    }
}
