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
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.ParseException
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors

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
    fun getDateTextNumericDoesNotBuildItsFormatterAgainForEveryDate() {
        val calendar = fixedUtcCalendar()
        DateTimeUtils.getDateTextNumeric(calendar)

        Mockito.mockStatic(DateFormat::class.java, Mockito.CALLS_REAL_METHODS).use { dateFormat ->
            repeat(100) { DateTimeUtils.getDateTextNumeric(calendar) }

            dateFormat.verifyNoInteractions()
        }
    }

    @Test
    fun getDateTextNumericIsTheSameWithEitherClockSetting() {
        val originalLocale = Locale.getDefault()
        val originalTimeZone = TimeZone.getDefault()
        val originalTimeFormat = Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)
        try {
            Locale.setDefault(Locale.US)
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val calendar = fixedUtcCalendar()

            for (clock in listOf("12", "24", "12")) {
                Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, clock)
                assertEquals("01/02/2020", DateTimeUtils.getDateTextNumeric(calendar))
            }
        } finally {
            Locale.setDefault(originalLocale)
            TimeZone.setDefault(originalTimeZone)
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, originalTimeFormat)
        }
    }

    @Test
    fun getDateTextNumericIsRightWhenTwoThreadsFormatAtOnce() {
        val dates = listOf(fixedUtcCalendar(), fixedUtcCalendar().apply { add(Calendar.DAY_OF_YEAR, 500) })
        val expected = dates.map { DateTimeUtils.getDateTextNumeric(it) }
        val start = CyclicBarrier(dates.size)
        val executor = Executors.newFixedThreadPool(dates.size)
        try {
            val wrong = executor.invokeAll(
                dates.indices.map { index ->
                    Callable {
                        start.await()
                        (1..5_000).count { DateTimeUtils.getDateTextNumeric(dates[index]) != expected[index] }
                    }
                }
            ).sumOf { it.get() }

            assertEquals(0, wrong)
        } finally {
            executor.shutdown()
        }
    }

    @Test
    fun getDateTextStringCachesFormatterAndInvalidatesOnLocaleTimeZoneOrClockChange() {
        val originalLocale = Locale.getDefault()
        val originalTimeZone = TimeZone.getDefault()
        val originalTimeFormat = Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)
        try {
            Locale.setDefault(Locale.US)
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
            val calendar = fixedUtcCalendar()

            val usUtc24Format1 = DateTimeUtils.getDateTextFormat(context)
            val usUtc24Format2 = DateTimeUtils.getDateTextFormat(context)
            assertSame(usUtc24Format1, usUtc24Format2)
            assertTrue(DateTimeUtils.getDateTextString(context, calendar).contains("15:04"))

            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
            val usUtc12Format = DateTimeUtils.getDateTextFormat(context)
            assertNotSame(usUtc24Format1, usUtc12Format)
            assertSame(usUtc12Format, DateTimeUtils.getDateTextFormat(context))
            assertTrue(DateTimeUtils.getDateTextString(context, calendar).contains("3:04"))

            Locale.setDefault(Locale.UK)
            val ukUtc12Format = DateTimeUtils.getDateTextFormat(context)
            assertNotSame(usUtc12Format, ukUtc12Format)
            assertSame(ukUtc12Format, DateTimeUtils.getDateTextFormat(context))

            // 2020-01-02 15:04 UTC is 2020-01-03 05:04 in Pacific/Kiritimati (UTC+14).
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
            val ukPlus14Format = DateTimeUtils.getDateTextFormat(context)
            assertNotSame(ukUtc12Format, ukPlus14Format)
            assertSame(ukPlus14Format, DateTimeUtils.getDateTextFormat(context))
            assertTrue(DateTimeUtils.getDateTextString(context, calendar).contains("5:04"))
        } finally {
            Locale.setDefault(originalLocale)
            TimeZone.setDefault(originalTimeZone)
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, originalTimeFormat)
        }
    }

    @Test
    fun getDateTextStringDoesNotRebuildPatternForEveryDate() {
        val calendar = fixedUtcCalendar()
        DateTimeUtils.getDateTextString(context, calendar)

        Mockito.mockStatic(DateFormat::class.java, Mockito.CALLS_REAL_METHODS).use { dateFormat ->
            repeat(100) { DateTimeUtils.getDateTextString(context, calendar) }

            dateFormat.verify(
                { DateFormat.getBestDateTimePattern(Mockito.any(), Mockito.anyString()) },
                Mockito.never(),
            )
        }
    }

    @Test
    fun getDateTextStringIsRightWhenTwoThreadsFormatAtOnce() {
        val dates = listOf(fixedUtcCalendar(), fixedUtcCalendar().apply { add(Calendar.DAY_OF_YEAR, 500) })
        val expected = dates.map { DateTimeUtils.getDateTextString(context, it) }
        val start = CyclicBarrier(dates.size)
        val executor = Executors.newFixedThreadPool(dates.size)
        try {
            val wrong = executor.invokeAll(
                dates.indices.map { index ->
                    Callable {
                        start.await()
                        (1..5_000).count { DateTimeUtils.getDateTextString(context, dates[index]) != expected[index] }
                    }
                }
            ).sumOf { it.get() }

            assertEquals(0, wrong)
        } finally {
            executor.shutdown()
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
