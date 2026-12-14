package com.archstone.connect;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TimeZone;
import org.json.JSONObject;

/**
 * The person's alert settings on this phone (ported from the native app's alerts/AlertSettings.kt). The web-wrapper app
 * has no Alerts screen of its own, so these are the native defaults; the sounds follow the CRM's choice for new leads
 * and follow-ups (taken from each push), and {@link #apply(Context, String)} lets the CRM page change the rest.
 */
public final class AlertSettings {
    /** Strong: the ring repeats until tapped (up to 60 s). Normal: it rings once. */
    public boolean strong = true;
    public String leadSound = Sounds.DEFAULT_LEAD;
    public String followUpSound = Sounds.DEFAULT_FOLLOW_UP;
    public boolean vibrate = true;
    /** Ring like an incoming call (full screen, also on the lock screen) for new leads and due follow-ups. */
    public boolean fullScreen = true;
    /** Minutes before a follow-up is due for the early reminder; 0 = none. */
    public int minutesBefore = 5;
    /** An alarm at the due time itself. */
    public boolean atDueTime = true;
    public boolean quietEnabled = false;
    /** Minutes after local midnight. Quiet hours may run past midnight (21:00 to 08:00). */
    public int quietStart = 21 * 60;
    public int quietEnd = 8 * 60;
    /** During quiet hours, still ring for leads marked hot. */
    public boolean hotRingsInQuiet = true;
    /** The customer's name on the lock screen. Off by default; the phone number is never shown there. */
    public boolean nameOnLockScreen = false;

    public boolean insistent() {
        return strong;
    }

    public AlertSettings copy() {
        AlertSettings s = new AlertSettings();
        s.strong = strong; s.leadSound = leadSound; s.followUpSound = followUpSound; s.vibrate = vibrate;
        s.fullScreen = fullScreen; s.minutesBefore = minutesBefore; s.atDueTime = atDueTime; s.quietEnabled = quietEnabled;
        s.quietStart = quietStart; s.quietEnd = quietEnd; s.hotRingsInQuiet = hotRingsInQuiet; s.nameOnLockScreen = nameOnLockScreen;
        return s;
    }

    static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** Quiet hours in the phone's own time zone. */
    public static final class QuietHours {
        private QuietHours() {}

        public static boolean isQuiet(AlertSettings s, long nowMs, TimeZone zone) {
            if (!s.quietEnabled || s.quietStart == s.quietEnd) return false;
            int m = AlertTime.minuteOfDay(nowMs, zone);
            return s.quietStart < s.quietEnd ? m >= s.quietStart && m < s.quietEnd : m >= s.quietStart || m < s.quietEnd;
        }

        /** Whether an alert should ring (sound, full screen) or arrive quietly. */
        public static boolean shouldRing(AlertSettings s, long nowMs, boolean hot, TimeZone zone) {
            return !isQuiet(s, nowMs, zone) || (hot && s.hotRingsInQuiet);
        }
    }

    /** The CRM's built-in sounds that can ring as an alarm (res/raw/crm_*.wav). */
    public static final class Sounds {
        private Sounds() {}

        public static final String DEFAULT_LEAD = "chime";
        public static final String DEFAULT_FOLLOW_UP = "bell";
        public static final Map<String, String> BUILTIN = new LinkedHashMap<>();
        static {
            BUILTIN.put("chime", "New lead chime");
            BUILTIN.put("bell", "Reminder bell");
            BUILTIN.put("ping", "Soft ping");
            BUILTIN.put("pop", "Message pop");
            BUILTIN.put("visit", "Visit tone");
            BUILTIN.put("knock", "Approval knock");
            BUILTIN.put("success", "Success celebration");
            BUILTIN.put("glow", "Gentle glow");
        }

        public static String valid(String key, String fallback) {
            return key != null && BUILTIN.containsKey(key) ? key : fallback;
        }

        /**
         * A CRM choice ("builtin:chime", "upload:3", "none") as the built-in key an alarm channel can ring. An uploaded
         * sound can't be a channel sound, so it rings the built-in default for that alert; null for "none" or no choice
         * (keep what the phone has).
         */
        public static String fromChoice(String choice, String fallback) {
            if (choice == null || choice.isEmpty() || "none".equals(choice)) return null;
            if (choice.startsWith("builtin:")) return valid(choice.substring(8), fallback);
            return fallback;
        }
    }

    // ---- Kept in the app's private preferences (read by receivers too, so plain SharedPreferences) ----

    public static final String PREFS = "archstone-alerts";

    static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static AlertSettings load(Context context) {
        SharedPreferences p = prefs(context);
        AlertSettings s = new AlertSettings();
        s.strong = !"normal".equals(p.getString("loudness", "strong"));
        s.leadSound = Sounds.valid(p.getString("lead_sound", null), Sounds.DEFAULT_LEAD);
        s.followUpSound = Sounds.valid(p.getString("follow_up_sound", null), Sounds.DEFAULT_FOLLOW_UP);
        s.vibrate = p.getBoolean("vibrate", true);
        s.fullScreen = p.getBoolean("full_screen", true);
        s.minutesBefore = clamp(p.getInt("minutes_before", 5), 0, 120);
        s.atDueTime = p.getBoolean("at_due", true);
        s.quietEnabled = p.getBoolean("quiet", false);
        s.quietStart = clamp(p.getInt("quiet_start", 21 * 60), 0, 1439);
        s.quietEnd = clamp(p.getInt("quiet_end", 8 * 60), 0, 1439);
        s.hotRingsInQuiet = p.getBoolean("hot_in_quiet", true);
        s.nameOnLockScreen = p.getBoolean("name_on_lock", false);
        return s;
    }

    public static void save(Context context, AlertSettings s) {
        prefs(context).edit()
            .putString("loudness", s.strong ? "strong" : "normal")
            .putString("lead_sound", s.leadSound)
            .putString("follow_up_sound", s.followUpSound)
            .putBoolean("vibrate", s.vibrate)
            .putBoolean("full_screen", s.fullScreen)
            .putInt("minutes_before", s.minutesBefore)
            .putBoolean("at_due", s.atDueTime)
            .putBoolean("quiet", s.quietEnabled)
            .putInt("quiet_start", s.quietStart)
            .putInt("quiet_end", s.quietEnd)
            .putBoolean("hot_in_quiet", s.hotRingsInQuiet)
            .putBoolean("name_on_lock", s.nameOnLockScreen)
            .apply();
    }

    /**
     * For a bridge call from the CRM page (optional): a JSON object with any of loudness ("strong" | "normal"),
     * leadSound, followUpSound, vibrate, fullScreen, minutesBefore, atDueTime, quietEnabled, quietStart, quietEnd,
     * hotRingsInQuiet, nameOnLockScreen. Unknown or invalid values are ignored. Alarms are set again afterwards.
     */
    public static boolean apply(Context context, String json) {
        try {
            JSONObject o = new JSONObject(json);
            AlertSettings s = load(context);
            if (o.has("loudness")) s.strong = !"normal".equals(o.optString("loudness"));
            if (o.has("leadSound")) s.leadSound = Sounds.valid(o.optString("leadSound"), s.leadSound);
            if (o.has("followUpSound")) s.followUpSound = Sounds.valid(o.optString("followUpSound"), s.followUpSound);
            if (o.has("vibrate")) s.vibrate = o.optBoolean("vibrate", s.vibrate);
            if (o.has("fullScreen")) s.fullScreen = o.optBoolean("fullScreen", s.fullScreen);
            if (o.has("minutesBefore")) s.minutesBefore = clamp(o.optInt("minutesBefore", s.minutesBefore), 0, 120);
            if (o.has("atDueTime")) s.atDueTime = o.optBoolean("atDueTime", s.atDueTime);
            if (o.has("quietEnabled")) s.quietEnabled = o.optBoolean("quietEnabled", s.quietEnabled);
            if (o.has("quietStart")) s.quietStart = clamp(o.optInt("quietStart", s.quietStart), 0, 1439);
            if (o.has("quietEnd")) s.quietEnd = clamp(o.optInt("quietEnd", s.quietEnd), 0, 1439);
            if (o.has("hotRingsInQuiet")) s.hotRingsInQuiet = o.optBoolean("hotRingsInQuiet", s.hotRingsInQuiet);
            if (o.has("nameOnLockScreen")) s.nameOnLockScreen = o.optBoolean("nameOnLockScreen", s.nameOnLockScreen);
            save(context, s);
            AlertChannels.ensure(context);
            FollowUpAlarms.reschedule(context);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** The CRM's sound choice from a push, so the alarm channel rings the person's chosen built-in sound. */
    static void followCrmSound(Context context, AlertInfo.Kind kind, String choice) {
        AlertSettings s = load(context);
        if (kind == AlertInfo.Kind.NEW_LEAD) {
            String key = Sounds.fromChoice(choice, Sounds.DEFAULT_LEAD);
            if (key == null || key.equals(s.leadSound)) return;
            s.leadSound = key;
        } else {
            String key = Sounds.fromChoice(choice, Sounds.DEFAULT_FOLLOW_UP);
            if (key == null || key.equals(s.followUpSound)) return;
            s.followUpSound = key;
        }
        save(context, s);
    }

    /** "I've switched on autostart", for phones where Android can't tell (Xiaomi, Oppo, Vivo, Realme...). */
    public static boolean autostartConfirmed(Context context) {
        return prefs(context).getBoolean("autostart_ok", false);
    }

    public static void setAutostartConfirmed(Context context, boolean ok) {
        prefs(context).edit().putBoolean("autostart_ok", ok).apply();
    }

    /** When a lead last rang, so a push and a local alarm for the same lead don't ring twice within minutes. */
    static long lastRing(Context context, String key) {
        return prefs(context).getLong("ring_" + key, 0L);
    }

    static void markRing(Context context, String key, long at) {
        prefs(context).edit().putLong("ring_" + key, at).apply();
    }

    /**
     * The CRM's screenshot rule for the ring screen (it shows the lead's name). Blocked unless the CRM said otherwise:
     * kept from /api/auth/me (FollowUpSync) and from the page's setScreenProtection call (SHELL may forward it here).
     */
    public static boolean screenBlocked(Context context) {
        return prefs(context).getBoolean("screen_block", true);
    }

    public static void setScreenBlocked(Context context, boolean block) {
        prefs(context).edit().putBoolean("screen_block", block).apply();
    }
}
