package com.automattic.simplenote.utils

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

object DateTimeUtils {
    @JvmStatic
    fun getDateText(context: Context?, calendar: Calendar?): String {
        if (context == null || calendar == null) {
            return ""
        }

        return DateUtils.getRelativeDateTimeString(
            context,
            calendar.timeInMillis,
            Calendar.getInstance().timeInMillis,
            0L,
            DateUtils.FORMAT_ABBREV_ALL
        ).toString()
    }

    @JvmStatic
    fun getDateTextNumeric(date: Calendar?): String {
        if (date == null) {
            return ""
        }

        val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "MM/dd/yyyy")
        return SimpleDateFormat(pattern, Locale.getDefault()).format(date.time)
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
