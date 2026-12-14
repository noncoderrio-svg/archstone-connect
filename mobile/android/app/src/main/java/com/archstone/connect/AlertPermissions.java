package com.archstone.connect;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The phone settings strong alerts need, in the order they are asked (ported from the native app's
 * alerts/AlertPermissions.kt). None of these is a runtime permission prompt: each opens a system settings page, or for
 * the alarm volume raises it to a safe level on a tap. Optional lines are offered, never pushed. For SHELL's
 * permissions screen and the permissionsStatus() bridge call; SHELL keeps the order numbers (exact alarm 50,
 * full-screen 52, Do Not Disturb optional, battery 90, autostart optional).
 */
public final class AlertPermissions {
    private AlertPermissions() {}

    public enum Key { EXACT_ALARM, FULL_SCREEN, DO_NOT_DISTURB, BATTERY, AUTOSTART, ALARM_VOLUME }

    public static final class Item {
        public final Key key;
        public final String title;
        public final String why;
        public final boolean optional;
        /** The button that fixes it. */
        public final String action;
        /** SHELL's list order. */
        public final int order;

        Item(Key key, String title, String why, boolean optional, String action, int order) {
            this.key = key;
            this.title = title;
            this.why = why;
            this.optional = optional;
            this.action = action;
            this.order = order;
        }
    }

    /** Brands whose phones stop apps in the background unless "Autostart" is switched on by hand. */
    private static final Set<String> AUTOSTART_BRANDS = new HashSet<>(Arrays.asList(
        "xiaomi", "redmi", "poco", "oppo", "realme", "oneplus", "vivo", "iqoo", "huawei", "honor", "asus", "letv", "tecno", "infinix"));

    public static boolean needsAutostart(String manufacturer) {
        return manufacturer != null && AUTOSTART_BRANDS.contains(manufacturer.trim().toLowerCase(Locale.ROOT));
    }

    /** The lines for this phone (pure: SDK level and maker passed in, unit-tested). */
    public static List<Item> items(int sdk, String manufacturer) {
        List<Item> out = new ArrayList<>();
        // Android 12 asks for exact alarms in settings; 13+ grants USE_EXACT_ALARM at install, so the line shows as allowed.
        if (sdk >= 31) out.add(new Item(Key.EXACT_ALARM, "Exact reminder alarms",
            "Follow-up reminders ring at the right minute, not a few minutes late.", false, "Allow", 50));
        out.add(new Item(Key.FULL_SCREEN, "Full-screen alerts",
            "A new lead rings like an incoming call, even on the lock screen.", false, "Allow", 52));
        out.add(new Item(Key.DO_NOT_DISTURB, "Ring on Do Not Disturb",
            "Ring even on silent or Do Not Disturb for urgent leads. You can leave this off.", true, "Allow", 60));
        out.add(new Item(Key.BATTERY, "Battery", "So reminders and call sync keep working.", false, "Allow", 90));
        if (needsAutostart(manufacturer)) out.add(new Item(Key.AUTOSTART, "Autostart", autostartHow(manufacturer), true, "Open", 95));
        out.add(new Item(Key.ALARM_VOLUME, "Alarm volume", "Lead alerts and reminders ring at your alarm volume.", false, "Raise", 98));
        return out;
    }

    public static List<Item> items() {
        return items(Build.VERSION.SDK_INT, Build.MANUFACTURER);
    }

    /** One plain line per brand on where the switch is. */
    public static String autostartHow(String manufacturer) {
        switch (manufacturer == null ? "" : manufacturer.trim().toLowerCase(Locale.ROOT)) {
            case "xiaomi": case "redmi": case "poco":
                return "Security app → Permissions → Autostart → switch on Archstone Connect.";
            case "oppo": case "realme": case "oneplus":
                return "Settings → Apps → Archstone Connect → Battery → allow background and auto launch.";
            case "vivo": case "iqoo":
                return "i Manager → App manager → Autostart → switch on Archstone Connect.";
            case "huawei": case "honor":
                return "Settings → Battery → App launch → Archstone Connect → Manage manually, all on.";
            default:
                return "Allow Archstone Connect to start in the background (Autostart) in your phone's settings.";
        }
    }

    public static boolean granted(Context context, Key key) {
        switch (key) {
            case EXACT_ALARM: return AlertNotifier.canExact(context);
            case FULL_SCREEN: return AlertNotifier.canUseFullScreen(context);
            case DO_NOT_DISTURB: return AlertChannels.dndGranted(context);
            case BATTERY: {
                PowerManager pm = context.getSystemService(PowerManager.class);
                return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
            }
            case AUTOSTART: return AlertSettings.autostartConfirmed(context);
            case ALARM_VOLUME: return alarmVolume(context)[0] > 0;
            default: return false;
        }
    }

    /** { current, max } of the alarm stream. */
    public static int[] alarmVolume(Context context) {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) return new int[] { 1, 1 };
        return new int[] { audio.getStreamVolume(AudioManager.STREAM_ALARM), audio.getStreamMaxVolume(AudioManager.STREAM_ALARM) };
    }

    public static int safeVolume(int max) {
        int v = (int) (max * 0.6f + 0.5f);
        return Math.max(1, Math.min(Math.max(1, max), v));
    }

    /** Raises the alarm volume to about 60 % when it is lower, only when the person taps the button. */
    public static boolean raiseAlarmVolume(Context context) {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) return false;
        int[] v = alarmVolume(context);
        int safe = safeVolume(v[1]);
        if (v[0] >= safe) return true;
        try {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, safe, AudioManager.FLAG_SHOW_UI);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The settings page that fixes the line, or null when the fix is not a page (alarm volume). */
    public static Intent settingsIntent(Context context, Key key) {
        String pkg = context.getPackageName();
        Intent i;
        switch (key) {
            case EXACT_ALARM:
                // Only Android 12 (31-32) needs the page; 13+ has the permission from install.
                i = Build.VERSION.SDK_INT >= 31 ? new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + pkg)) : null;
                break;
            case FULL_SCREEN:
                i = Build.VERSION.SDK_INT >= 34 ? new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + pkg))
                    : appNotificationSettings(pkg);
                break;
            case DO_NOT_DISTURB:
                i = new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);
                break;
            case BATTERY:
                i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + pkg));
                break;
            case AUTOSTART:
                i = autostartIntent(context);
                break;
            default:
                i = null;
        }
        return i == null ? null : i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /** When a settings page can't be opened on this phone: the app's own details page. */
    public static Intent fallbackIntent(Context context) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.getPackageName()))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /**
     * Fixes one line: opens its settings page (or the app's details page if that one can't open) or raises the alarm
     * volume. Autostart can't be read back from Android, so opening its page counts as confirmed. True when something
     * was done.
     */
    public static boolean fix(Context context, Key key) {
        if (key == Key.ALARM_VOLUME) return raiseAlarmVolume(context);
        Intent i = settingsIntent(context, key);
        if (i == null) return false;
        try {
            context.startActivity(i);
        } catch (RuntimeException e) {
            try { context.startActivity(fallbackIntent(context)); } catch (RuntimeException ignored) { return false; }
        }
        if (key == Key.AUTOSTART) AlertSettings.setAutostartConfirmed(context, true);
        return true;
    }

    private static Intent appNotificationSettings(String pkg) {
        if (Build.VERSION.SDK_INT >= 26) return new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg);
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg));
    }

    private static Intent autostartIntent(Context context) {
        ComponentName[] candidates = {
            new ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            new ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            new ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            new ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            new ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            new ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            new ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
            new ComponentName("com.asus.mobilemanager", "com.asus.mobilemanager.entry.FunctionActivity"),
        };
        PackageManager pm = context.getPackageManager();
        for (ComponentName c : candidates) {
            Intent i = new Intent().setComponent(c);
            try {
                if (pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY) != null) return i;
            } catch (RuntimeException ignored) { }
        }
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.getPackageName()));
    }

    /**
     * The lines and their state as JSON, for SHELL's permissionsStatus(): [{ key, title, why, optional, action, order,
     * ok, detail }]. key is the lower-case name ("exact_alarm", "full_screen", ...).
     */
    public static JSONArray statusJson(Context context) {
        JSONArray out = new JSONArray();
        for (Item item : items()) {
            try {
                boolean ok = granted(context, item.key);
                String detail = null;
                if (item.key == Key.ALARM_VOLUME) {
                    int[] v = alarmVolume(context);
                    detail = v[0] == 0 ? "Alarm volume is off; alerts would be silent." : "Alarm volume " + v[0] + " of " + v[1] + ".";
                } else if (item.key == Key.EXACT_ALARM && !ok) {
                    detail = "Reminders may ring a few minutes late.";
                } else if (item.key == Key.FULL_SCREEN && !ok) {
                    detail = "Alerts show as a banner only.";
                }
                out.put(new JSONObject().put("key", item.key.name().toLowerCase(Locale.ROOT)).put("title", item.title).put("why", item.why)
                    .put("optional", item.optional).put("action", item.action).put("order", item.order).put("ok", ok)
                    .put("detail", detail == null ? JSONObject.NULL : detail));
            } catch (org.json.JSONException ignored) { }
        }
        return out;
    }

    /** "exact_alarm" -> EXACT_ALARM, or null. */
    public static Key keyOf(String name) {
        if (name == null) return null;
        try {
            return Key.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
