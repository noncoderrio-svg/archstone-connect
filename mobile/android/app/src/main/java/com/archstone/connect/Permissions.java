package com.archstone.connect;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * App 1.6: reads and asks the lines of {@link PermissionList} on this phone. An app cannot grant itself anything:
 * each line is either Android's own prompt or a system settings page the person answers there.
 */
final class Permissions {
    private Permissions() {}

    private static final String PREFS = "archstone-permissions";

    static List<PermissionList.Item> items(Context context) {
        return PermissionList.items(Build.VERSION.SDK_INT, AppSession.get(context), Build.MANUFACTURER);
    }

    static boolean has(Context context, String permission) {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean isGranted(Context context, PermissionList.Item item) {
        try {
            switch (item.id) {
                case PermissionList.NOTIFICATIONS:
                    // Also off when a new-lead or follow-up alert channel was switched off: those alerts would not show.
                    return NotificationManagerCompat.from(context).areNotificationsEnabled() && runtimeGranted(context, item)
                        && alertChannelsOn(context);
                case PermissionList.EXACT_ALARM:
                    return canExact(context);
                case PermissionList.FULL_SCREEN:
                    return canUseFullScreen(context);
                case PermissionList.DO_NOT_DISTURB:
                    return dndGranted(context);
                case PermissionList.BATTERY:
                    return ignoringBattery(context);
                case PermissionList.AUTOSTART:
                    // The phone does not let apps read it: counted once the person has opened the page from here.
                    return prefs(context).getBoolean("autostart_opened", false);
                default:
                    return runtimeGranted(context, item);
            }
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean alertChannelsOn(Context context) {
        try {
            String[] channels = AlertChannels.ensure(context);
            return AlertNotifier.canPost(context, channels[0]) && AlertNotifier.canPost(context, channels[1]);
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static boolean runtimeGranted(Context context, PermissionList.Item item) {
        if (item.runtime.isEmpty()) return true;
        if (item.anyOf) {
            for (String p : item.runtime) if (has(context, p)) return true;
            return false;
        }
        for (String p : item.runtime) if (!has(context, p)) return false;
        return true;
    }

    /** The runtime permissions of a line still to ask (all of the group, so "precise" is offered with "approximate"). */
    static String[] toAsk(Context context, PermissionList.Item item) {
        if (item.kind != PermissionList.Kind.RUNTIME || isGranted(context, item)) return new String[0];
        List<String> out = new ArrayList<>();
        for (String p : item.runtime) if (!has(context, p)) out.add(p);
        return out.toArray(new String[0]);
    }

    static boolean canExact(Context context) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        return alarms == null || alarms.canScheduleExactAlarms();
    }

    static boolean canUseFullScreen(Context context) {
        if (Build.VERSION.SDK_INT < 34) return true;
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        return nm == null || nm.canUseFullScreenIntent();
    }

    static boolean dndGranted(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        return nm != null && nm.isNotificationPolicyAccessGranted();
    }

    static boolean ignoringBattery(Context context) {
        PowerManager pm = context.getSystemService(PowerManager.class);
        return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    /** The system page "Allow all" opens for a SCREEN line, or null. */
    static Intent requestScreen(Context context, PermissionList.Item item) {
        String pkg = "package:" + context.getPackageName();
        switch (item.id) {
            case PermissionList.EXACT_ALARM:
                return Build.VERSION.SDK_INT >= 31 ? new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse(pkg)) : null;
            case PermissionList.FULL_SCREEN:
                return Build.VERSION.SDK_INT >= 34 ? new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse(pkg)) : null;
            case PermissionList.DO_NOT_DISTURB:
                return new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);
            case PermissionList.BATTERY:
                return batteryRequest(context);
            default:
                return null;
        }
    }

    @android.annotation.SuppressLint("BatteryLife")
    private static Intent batteryRequest(Context context) {
        return new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + context.getPackageName()));
    }

    /** Where a line is switched on by hand when it was refused, in the order to try. */
    static List<Intent> settingsPages(Context context, PermissionList.Item item) {
        String pkg = context.getPackageName();
        List<Intent> out = new ArrayList<>();
        switch (item.id) {
            case PermissionList.NOTIFICATIONS:
            case PermissionList.FULL_SCREEN:
                Intent screen = requestScreen(context, item);
                if (screen != null) out.add(screen);
                out.add(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg));
                break;
            case PermissionList.BATTERY:
                out.add(batteryRequest(context));
                out.add(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                break;
            case PermissionList.EXACT_ALARM:
            case PermissionList.DO_NOT_DISTURB:
                Intent page = requestScreen(context, item);
                if (page != null) out.add(page);
                break;
            case PermissionList.AUTOSTART:
                for (ComponentName c : AUTOSTART_PAGES) out.add(new Intent().setComponent(c));
                break;
            default:
                break;
        }
        out.add(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)));
        return out;
    }

    private static final ComponentName[] AUTOSTART_PAGES = {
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

    /** Opens the first page of the list this phone has. False when none could be opened. */
    static boolean openSettings(Activity from, PermissionList.Item item) {
        for (Intent intent : settingsPages(from, item)) {
            try {
                from.startActivity(intent);
                if (PermissionList.AUTOSTART.equals(item.id)) prefs(from).edit().putBoolean("autostart_opened", true).apply();
                return true;
            } catch (RuntimeException e) {
                // ActivityNotFoundException or SecurityException: try the next page.
            }
        }
        return false;
    }

    /** Remembers that Android's own prompt was shown for these, so a later refusal is known to be "don't ask again". */
    static void markAsked(Context context, String[] permissions) {
        SharedPreferences.Editor e = prefs(context).edit();
        for (String p : permissions) e.putBoolean("asked_" + p, true);
        e.apply();
    }

    /**
     * Android will not show its prompt again: asked before, refused, and no rationale offered (the person chose
     * "Don't allow" twice, or "Don't ask again"). Only the settings page can switch it on then.
     */
    static boolean blocked(Activity activity, String[] permissions) {
        for (String p : permissions) {
            if (!prefs(activity).getBoolean("asked_" + p, false)) return false;
            if (androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, p)) return false;
        }
        return permissions.length > 0;
    }

    /** For the CRM's Account page: every line for this person and whether it is allowed. */
    static String statusJson(Context context) {
        try {
            JSONArray list = new JSONArray();
            boolean allOk = true;
            for (PermissionList.Item item : items(context)) {
                boolean ok = isGranted(context, item);
                if (!ok && !item.optional) allOk = false;
                list.put(new JSONObject()
                    .put("id", item.id)
                    .put("title", item.title)
                    .put("why", item.why)
                    .put("granted", ok)
                    .put("optional", item.optional));
            }
            return new JSONObject()
                .put("signed_in", AppSession.get(context) != null)
                .put("all_ok", allOk)
                .put("items", list)
                .toString();
        } catch (Exception e) {
            return "{\"items\":[]}";
        }
    }

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The permission screen was shown after sign-in to this person on this phone (once each, and once after 1.6). */
    static boolean onboarded(Context context, int userId) {
        return prefs(context).getBoolean("onboarded_" + userId, false);
    }

    static void setOnboarded(Context context, int userId) {
        prefs(context).edit().putBoolean("onboarded_" + userId, true).apply();
    }
}
