package com.automattic.simplenote.utils

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SafeThemeListPreferenceTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `summary of a stored value is its matching entry`() {
        val preference = themePreference().apply { value = "1" }

        assertEquals("Dark", preference.getSummary())
    }

    @Test
    fun `unknown stored value falls back to the system theme entry`() {
        val preference = themePreference().apply { value = "99" }

        assertEquals("System", preference.getSummary())
    }

    @Test
    fun `unknown value falls back to the first entry when system value is absent`() {
        val preference = SafeThemeListPreference(context).apply {
            entries = arrayOf<CharSequence>("Light", "Dark")
            entryValues = arrayOf<CharSequence>("0", "1")
            summary = "Fallback"
            value = "99"
        }

        assertEquals("Light", preference.getSummary())
    }

    @Test
    fun `system entry is found by its value rather than by its index`() {
        val preference = SafeThemeListPreference(context).apply {
            entries = arrayOf<CharSequence>("System", "Light")
            entryValues = arrayOf<CharSequence>("2", "0")
            value = "99"
        }

        assertEquals("System", preference.getSummary())
    }

    @Test
    fun `null entries leave the declared summary untouched`() {
        val preference = themePreference().apply {
            entries = null
            value = "1"
        }

        assertEquals("Fallback", preference.getSummary())
    }

    @Test
    fun `empty entries with entry values crash in the superclass summary provider`() {
        val preference = themePreference().apply {
            entries = emptyArray()
            value = "1"
        }

        assertThrows(ArrayIndexOutOfBoundsException::class.java) { preference.getSummary() }
    }

    private fun themePreference(): SafeThemeListPreference = SafeThemeListPreference(context).apply {
        entries = arrayOf<CharSequence>("Light", "Dark", "System")
        entryValues = arrayOf<CharSequence>("0", "1", "2")
        summary = "Fallback"
    }
}
