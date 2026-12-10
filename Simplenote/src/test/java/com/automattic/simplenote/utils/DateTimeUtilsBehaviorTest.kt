package com.automattic.simplenote.utils

import android.app.Application
import android.provider.Settings
import android.text.format.DateFormat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.ParseException
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DateTimeUtilsBehaviorTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun formattingMethodsReturnEmptyStringWhenCalendarIsNullWithValidContext() {
        assertEquals("", DateTimeUtils.getDateText(context, null))
        assertEquals("", DateTimeUtils.getDateTextString(context, null))
    }

    @Test
    fun getDateTextReturnsNonEmptyRelativeTextForValidContextAndCalendar() {
        val calendar = fixedUtcCalendar()

        val result = DateTimeUtils.getDateText(context, calendar)

        assertTrue(result.isNotBlank())
    }

    @Test
    fun getDateTextNumericAndStringFormatAccordingToLocaleAndClockSetting() {
        val originalLocale = Locale.getDefault()
        val originalTimeZone = TimeZone.getDefault()
        val originalTimeFormat = Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)
        try {
            Locale.setDefault(Locale.US)
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val calendar = fixedUtcCalendar()

            assertEquals("01/02/2020", DateTimeUtils.getDateTextNumeric(calendar))

            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
            assertTrue(DateFormat.is24HourFormat(context))
            assertTrue(DateTimeUtils.getDateTextString(context, calendar).contains("15:04"))

            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
            assertTrue(DateTimeUtils.getDateTextString(context, calendar).contains("3:04"))
        } finally {
            Locale.setDefault(originalLocale)
            TimeZone.setDefault(originalTimeZone)
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, originalTimeFormat)
        }
    }

    @Test
    fun getDateCalendarThrowsParseExceptionForMalformedTimestamp() {
        assertThrows(ParseException::class.java) {
            DateTimeUtils.getDateCalendar("not-a-timestamp")
        }
    }

    private fun fixedUtcCalendar(): Calendar =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2020, Calendar.JANUARY, 2, 15, 4, 5)
            set(Calendar.MILLISECOND, 0)
        }
}
