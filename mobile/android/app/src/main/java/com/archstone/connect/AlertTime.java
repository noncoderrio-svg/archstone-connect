package com.archstone.connect;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * CRM times for the alerts. The CRM keeps times as UTC text, "YYYY-MM-DD HH:MM:SS". java.util, not java.time, because
 * this app still installs on Android 7 (java.time needs Android 8 without desugaring).
 */
public final class AlertTime {
    private AlertTime() {}

    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");

    private static SimpleDateFormat db() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        f.setTimeZone(UTC);
        f.setLenient(false);
        return f;
    }

    /** Milliseconds since 1970, or -1 when the text is not a CRM time. Also takes ISO text ("2026-12-14T08:30:00Z"). */
    public static long parse(String s) {
        if (s == null) return -1;
        String t = s.trim();
        if (t.length() < 19) return -1;
        String head = t.substring(0, 19).replace('T', ' ');
        ParsePosition pos = new ParsePosition(0);
        Date d = db().parse(head, pos);
        if (d == null || pos.getIndex() != 19) return -1;
        String rest = t.substring(19);
        // "2026-12-14 08:30:00", "...Z", "....000Z": all UTC. An explicit other offset is not a CRM time.
        if (!rest.isEmpty() && !rest.matches("(\\.\\d{1,9})?Z?")) return -1;
        return d.getTime();
    }

    /** For sending to the CRM (UTC, the pattern the server checks). */
    public static String toDb(long ms) {
        return db().format(new Date(ms));
    }

    /** "14 Dec, 2:00 pm" in the phone's time zone. */
    public static String friendly(String s, TimeZone zone) {
        long ms = parse(s);
        if (ms < 0) return s == null ? "" : s;
        SimpleDateFormat f = new SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH);
        f.setTimeZone(zone);
        return f.format(new Date(ms)).replace("AM", "am").replace("PM", "pm");
    }

    /** Minutes after local midnight. */
    public static int minuteOfDay(long ms, TimeZone zone) {
        Calendar c = Calendar.getInstance(zone, Locale.US);
        c.setTimeInMillis(ms);
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
    }
}
