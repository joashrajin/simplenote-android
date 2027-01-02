package com.automattic.simplenote.utils

import android.content.Context
import android.text.format.DateFormat
import androidx.annotation.VisibleForTesting
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object DateTimeUtils {
    private class NumericDateFormat(val locale: Locale, val zoneId: String, val format: SimpleDateFormat)

    private class DateTextFormat(
        val locale: Locale,
        val zoneId: String,
        val is24Hour: Boolean,
        val format: SimpleDateFormat,
    )

    // One for each thread, because a SimpleDateFormat can't be shared between them
    private val numericDateFormats = ThreadLocal<NumericDateFormat>()
    private val dateTextFormats = ThreadLocal<DateTextFormat>()

    private val utcIsoDateFormats = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
    }

    private val utcIsoDateFormat: SimpleDateFormat
        get() = checkNotNull(utcIsoDateFormats.get())

    @JvmStatic
    fun formatUtcIsoDate(milliseconds: Long): String = utcIsoDateFormat.format(Date(milliseconds))

    @JvmStatic
    fun getDateTextNumeric(date: Calendar?): String {
        if (date == null) {
            return ""
        }

        return getNumericDateFormat().format(date.time)
    }

    @VisibleForTesting
    internal fun getNumericDateFormat(): SimpleDateFormat {
        val locale = Locale.getDefault()
        val zone = TimeZone.getDefault()
        val kept = numericDateFormats.get()
        if (kept != null && kept.locale == locale && kept.zoneId == zone.id) {
            return kept.format
        }

        val format = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "MM/dd/yyyy"), locale)
        format.timeZone = zone
        numericDateFormats.set(NumericDateFormat(locale, zone.id, format))
        return format
    }

    @JvmStatic
    fun getDateTextString(context: Context?, calendar: Calendar?): String {
        if (context == null || calendar == null) {
            return ""
        }

        return getDateTextFormat(context).format(calendar.time)
    }

    @VisibleForTesting
    internal fun getDateTextFormat(context: Context): SimpleDateFormat {
        val locale = Locale.getDefault()
        val zone = TimeZone.getDefault()
        val is24Hour = DateFormat.is24HourFormat(context)
        val kept = dateTextFormats.get()
        if (kept != null && kept.locale == locale && kept.zoneId == zone.id && kept.is24Hour == is24Hour) {
            return kept.format
        }

        val skeleton = if (is24Hour) "MMM dd, yyyy, H:mm" else "MMM dd, yyyy, h:mm"
        val pattern = DateFormat.getBestDateTimePattern(locale, skeleton)
        val format = SimpleDateFormat(pattern, locale)
        format.timeZone = zone
        dateTextFormats.set(DateTextFormat(locale, zone.id, is24Hour, format))
        return format
    }

    @JvmStatic
    @Throws(ParseException::class)
    fun getDateCalendar(json: String?): Calendar {
        if (json == null) {
            throw ParseException("Date string is null", 0)
        }

        val parsedDate = utcIsoDateFormat.parse(json)
            ?: throw ParseException("Unable to parse date: $json", 0)

        return Calendar.getInstance().apply {
            time = parsedDate
        }
    }
}
