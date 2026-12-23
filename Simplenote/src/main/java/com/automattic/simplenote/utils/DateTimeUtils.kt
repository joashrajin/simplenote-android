package com.automattic.simplenote.utils

import android.content.Context
import android.text.format.DateFormat
import androidx.annotation.VisibleForTesting
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

object DateTimeUtils {
    private data class CachedNumericDateFormat(
        val locale: Locale,
        val timeZone: TimeZone,
        val format: SimpleDateFormat,
    )

    private val numericDateFormatCache = ThreadLocal<CachedNumericDateFormat?>()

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
        val timeZone = TimeZone.getDefault()
        val cached = numericDateFormatCache.get()
        if (cached != null && cached.locale == locale && cached.timeZone == timeZone) {
            return cached.format
        }

        val pattern = DateFormat.getBestDateTimePattern(locale, "MM/dd/yyyy")
        val format = SimpleDateFormat(pattern, locale).apply {
            this.timeZone = timeZone
        }
        numericDateFormatCache.set(CachedNumericDateFormat(locale, timeZone.clone() as TimeZone, format))
        return format
    }

    @JvmStatic
    fun getDateTextString(context: Context?, calendar: Calendar?): String {
        if (context == null || calendar == null) {
            return ""
        }

        val skeleton = if (DateFormat.is24HourFormat(context)) "MMM dd, yyyy, H:mm" else "MMM dd, yyyy, h:mm"
        val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton)
        return SimpleDateFormat(pattern, Locale.getDefault()).format(calendar.time)
    }

    @JvmStatic
    @Throws(ParseException::class)
    fun getDateCalendar(json: String?): Calendar {
        if (json == null) {
            throw ParseException("Date string is null", 0)
        }

        val pattern = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'"
        val dateFormat = SimpleDateFormat(pattern, Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val parsedDate = dateFormat.parse(json)
            ?: throw ParseException("Unable to parse date: $json", 0)

        return Calendar.getInstance().apply {
            time = parsedDate
        }
    }
}
