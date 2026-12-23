package com.automattic.simplenote.utils

import android.app.Application
import android.provider.Settings
import android.text.format.DateFormat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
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
        assertEquals("", DateTimeUtils.getDateTextString(context, null))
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
    fun getDateTextNumericCachesFormatterAndInvalidatesOnLocaleOrTimeZoneChange() {
        val originalLocale = Locale.getDefault()
        val originalTimeZone = TimeZone.getDefault()
        try {
            Locale.setDefault(Locale.US)
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val calendar = fixedUtcCalendar()

            val usUtcFormat1 = DateTimeUtils.getNumericDateFormat()
            val usUtcFormat2 = DateTimeUtils.getNumericDateFormat()
            assertSame(usUtcFormat1, usUtcFormat2)
            assertEquals("01/02/2020", DateTimeUtils.getDateTextNumeric(calendar))

            Locale.setDefault(Locale.UK)
            val ukUtcFormat = DateTimeUtils.getNumericDateFormat()
            assertNotSame(usUtcFormat1, ukUtcFormat)
            assertSame(ukUtcFormat, DateTimeUtils.getNumericDateFormat())
            assertEquals("02/01/2020", DateTimeUtils.getDateTextNumeric(calendar))

            // 2020-01-02 15:04 UTC is 2020-01-03 05:04 in Pacific/Kiritimati (UTC+14).
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
            val ukPlus14Format = DateTimeUtils.getNumericDateFormat()
            assertNotSame(ukUtcFormat, ukPlus14Format)
            assertSame(ukPlus14Format, DateTimeUtils.getNumericDateFormat())
            assertEquals("03/01/2020", DateTimeUtils.getDateTextNumeric(calendar))
        } finally {
            Locale.setDefault(originalLocale)
            TimeZone.setDefault(originalTimeZone)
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
