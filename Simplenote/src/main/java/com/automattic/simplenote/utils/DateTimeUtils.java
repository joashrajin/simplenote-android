package com.automattic.simplenote.utils;

import android.content.Context;
import android.text.format.DateFormat;
import android.text.format.DateUtils;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

public class DateTimeUtils {
    public static String getDateText(Context context, Calendar calendar) {
        if (context == null || calendar == null) {
            return "";
        }

        CharSequence dateText = DateUtils.getRelativeDateTimeString(
                context,
                calendar.getTimeInMillis(),
                Calendar.getInstance().getTimeInMillis(),
                0L,
                DateUtils.FORMAT_ABBREV_ALL
        );

        return dateText.toString();
    }

    public static String getDateTextNumeric(Calendar date) {
        if (date == null) {
            return "";
        }

        String pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "MM/dd/yyyy");
        return new SimpleDateFormat(pattern, Locale.getDefault()).format(date.getTime());
    }

    public static String getDateTextString(Context context, Calendar calendar) {
        if (context == null || calendar == null) {
            return "";
        }

        String pattern = DateFormat.getBestDateTimePattern(
                Locale.getDefault(),
                DateFormat.is24HourFormat(context) ? "MMM dd, yyyy, H:mm" : "MMM dd, yyyy, h:mm"
        );
        return new SimpleDateFormat(pattern, Locale.getDefault()).format(calendar.getTime());
    }

    public static Calendar getDateCalendar(String json) throws ParseException {
        if (json == null) {
            throw new ParseException("Date string is null", 0);
        }

        String pattern = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'";
        SimpleDateFormat dateFormat = new SimpleDateFormat(pattern, Locale.US);
        dateFormat.setTimeZone(TimeZone.getTimeZone("UTC"));
        Date parsedDate = dateFormat.parse(json);
        if (parsedDate == null) {
            throw new ParseException("Unable to parse date: " + json, 0);
        }

        Calendar date = Calendar.getInstance();
        date.setTime(parsedDate);
        return date;
    }
}
