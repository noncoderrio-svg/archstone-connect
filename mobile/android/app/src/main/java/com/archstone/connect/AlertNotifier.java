package com.archstone.connect;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/** Posts, settles and cancels the strong alerts (ported from the native app's alerts/AlertNotifier.kt). */
public final class AlertNotifier {
    private AlertNotifier() {}

    /** A ringing alert rings at most this long, then stays as a normal notification. */
    public static final long RING_MS = 60_000L;
    /** The same lead (or task) doesn't ring twice within this time (a push and a local alarm, or two pushes). */
    public static final long DEDUP_MS = 3 * 60_000L;
    public static final int SNOOZE_MINUTES = 10;

    /** The time of the last ring this app started, so AlertSound never plays a second sound on top. */
    static volatile long lastRingAt = 0;

    /** Whether an alert rings: the pure rule (unit-tested). */
    static boolean shouldRing(AlertInfo a, boolean crmAllowsRing, AlertSettings s, long nowMs, long lastRingMs, TimeZone zone) {
        if (a.test) return true; // a test always rings, so the person hears exactly what an alert sounds like
        if (!crmAllowsRing) return false;
        if (!AlertSettings.QuietHours.shouldRing(s, nowMs, a.hot(), zone)) return false;
        return nowMs - lastRingMs >= DEDUP_MS;
    }

    /**
     * Posts the alert (ringing when allowed). False when Android would not show it (notifications switched off for the
     * app or this alert's channel): then nothing is marked as rung and the caller may fall back to the 1.5 way.
     */
    public static boolean show(Context context, AlertInfo alert, boolean crmAllowsRing) {
        AlertSettings s = AlertSettings.load(context);
        long now = System.currentTimeMillis();
        boolean ring = shouldRing(alert, crmAllowsRing, s, now, AlertSettings.lastRing(context, alert.ringKey()), TimeZone.getDefault());
        String[] channels = AlertChannels.ensure(context, s);
        String channel = !ring ? AlertChannels.QUIET : alert.kind == AlertInfo.Kind.NEW_LEAD ? channels[0] : channels[1];
        if (!canPost(context, channel)) return false;
        boolean soon = alert.kind == AlertInfo.Kind.FOLLOW_UP_SOON;
        boolean fullScreen = ring && s.fullScreen && !soon;
        boolean insistent = ring && s.insistent() && !soon;
        Notification n = build(context, alert, channel, fullScreen, insistent, s.nameOnLockScreen);
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return false;
        try {
            nm.notify(alert.notificationId(), n);
        } catch (RuntimeException e) {
            return false;
        }
        if (ring) {
            AlertSettings.markRing(context, alert.ringKey(), now);
            lastRingAt = now;
        }
        if (insistent) {
            schedule(context, AlertActions.settleIntent(context, alert), now + RING_MS, true, null);
            track(context, AlertActions.SETTLE, alert.notificationId());
            // Also settled from here while the app runs: without exact alarms the alarm above may come minutes late,
            // and the insistent sound would loop until then.
            settleLater(context.getApplicationContext(), alert);
        }
        // On screen, Android shows a banner instead of the full screen: open the ring screen ourselves.
        if (fullScreen && MainActivity.visible) {
            try {
                context.startActivity(AlertActivity.ringIntent(context, alert).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (RuntimeException ignored) {
                // The banner is there.
            }
        }
        return true;
    }

    /** Whether Android shows a notification on this channel: app notifications on, and the channel not switched off. */
    static boolean canPost(Context context, String channel) {
        try {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && channel != null) {
                NotificationManager nm = context.getSystemService(NotificationManager.class);
                android.app.NotificationChannel c = nm == null ? null : nm.getNotificationChannel(channel);
                if (c != null && c.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
            }
            return true;
        } catch (RuntimeException e) {
            return true; // unknown: post as before
        }
    }

    /**
     * Whether this phone itself rings new-lead and follow-up alerts: someone is signed in, it has a push token, and the
     * app's notifications and both strong alert channels are on. The CRM page then leaves those sounds to the phone.
     */
    static boolean ringsAlerts(Context context) {
        try {
            if (!AlertHttp.signedIn(context)) return false;
            String token = ArchstoneMessagingService.savedToken(context);
            if (token == null || token.isEmpty()) return false;
            String[] channels = AlertChannels.ensure(context);
            return canPost(context, channels[0]) && canPost(context, channels[1]);
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---- In-process settle (the alarm stays as the fallback when the app is not running) ----

    private static Handler mainHandler;
    private static final Map<Integer, Runnable> SETTLERS = new HashMap<>();

    private static synchronized Handler main() {
        if (mainHandler == null) mainHandler = new Handler(Looper.getMainLooper());
        return mainHandler;
    }

    private static void settleLater(Context app, AlertInfo alert) {
        final int id = alert.notificationId();
        try {
            Handler h = main();
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    synchronized (AlertNotifier.class) {
                        if (SETTLERS.get(id) != this) return; // replaced by a newer ring, or cancelled
                        SETTLERS.remove(id);
                    }
                    settle(app, alert);
                }
            };
            synchronized (AlertNotifier.class) {
                Runnable old = SETTLERS.put(id, r);
                if (old != null) h.removeCallbacks(old);
            }
            h.postDelayed(r, RING_MS);
        } catch (RuntimeException ignored) {
            // The alarm settles it.
        }
    }

    private static void dropSettler(int id) {
        Runnable old;
        synchronized (AlertNotifier.class) {
            old = SETTLERS.remove(id);
        }
        if (old != null && mainHandler != null) mainHandler.removeCallbacks(old);
    }

    /** After the ring time: the same notification, without sound, so it stays in the list. */
    public static void settle(Context context, AlertInfo alert) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (!isActive(nm, alert.notificationId())) return;
        AlertChannels.ensure(context);
        Notification n = build(context, alert, AlertChannels.QUIET, false, false, AlertSettings.load(context).nameOnLockScreen);
        try { nm.notify(alert.notificationId(), n); } catch (RuntimeException ignored) { }
        untrack(context, AlertActions.SETTLE, alert.notificationId());
    }

    private static boolean isActive(NotificationManager nm, int id) {
        try {
            for (StatusBarNotification sbn : nm.getActiveNotifications()) if (sbn.getId() == id) return true;
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static void cancel(Context context, AlertInfo alert) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        try { if (nm != null) nm.cancel(alert.notificationId()); } catch (RuntimeException ignored) { }
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am != null) am.cancel(AlertActions.settleIntent(context, alert));
        untrack(context, AlertActions.SETTLE, alert.notificationId());
        dropSettler(alert.notificationId());
    }

    // ---- Alarms that carry an alert's details (snoozed "ring again", the 60 s settle): kept so sign-out finds them ----

    private static final String KEY_PENDING = "alert_pending";

    static synchronized void track(Context context, String action, int notificationId) {
        Set<String> set = new HashSet<>(AlertSettings.prefs(context).getStringSet(KEY_PENDING, new HashSet<>()));
        set.add(action + "|" + notificationId);
        AlertSettings.prefs(context).edit().putStringSet(KEY_PENDING, set).apply();
    }

    static synchronized void untrack(Context context, String action, int notificationId) {
        Set<String> set = new HashSet<>(AlertSettings.prefs(context).getStringSet(KEY_PENDING, new HashSet<>()));
        if (!set.remove(action + "|" + notificationId)) return;
        AlertSettings.prefs(context).edit().putStringSet(KEY_PENDING, set).apply();
    }

    /**
     * Sign-out (SHELL calls this from the page's signedOut() and when the sign-in page opens): cancels every snoozed
     * "ring again" and settle alarm and every follow-up alarm, stops the follow-up sync, and takes every alert out of
     * the notification list, so nothing with the last person's customer names rings or stays on this phone.
     */
    public static synchronized void clearAll(Context context) {
        Context app = context.getApplicationContext();
        AlertHttp.markSignedOut(app);
        clearAlerts(app);
    }

    /**
     * The CRM answered 401 to work that started at session generation: the same clean-up as {@link #clearAll}, unless
     * someone signed in or out meanwhile (then that newer state stands).
     */
    static synchronized void clearAllIf(Context context, int generation) {
        Context app = context.getApplicationContext();
        if (AlertHttp.generation(app) != generation) return;
        AlertHttp.markSignedOut(app);
        clearAlerts(app);
    }

    private static synchronized void clearAlerts(Context app) {
        AlarmManager am = app.getSystemService(AlarmManager.class);
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        for (String entry : new HashSet<>(AlertSettings.prefs(app).getStringSet(KEY_PENDING, new HashSet<>()))) {
            int bar = entry.indexOf('|');
            if (bar < 0) continue;
            int id;
            try { id = Integer.parseInt(entry.substring(bar + 1)); } catch (NumberFormatException e) { continue; }
            PendingIntent pi = AlertActions.existing(app, entry.substring(0, bar), id);
            if (pi != null) {
                if (am != null) am.cancel(pi);
                pi.cancel();
            }
            try { if (nm != null) nm.cancel(id); } catch (RuntimeException ignored) { }
        }
        AlertSettings.prefs(app).edit().remove(KEY_PENDING).apply();
        synchronized (AlertNotifier.class) {
            if (mainHandler != null) for (Runnable r : SETTLERS.values()) mainHandler.removeCallbacks(r);
            SETTLERS.clear();
        }
        if (nm != null) {
            try {
                for (StatusBarNotification sbn : nm.getActiveNotifications()) if (AlertInfo.isAlertId(sbn.getId())) nm.cancel(sbn.getId());
            } catch (RuntimeException ignored) { }
        }
        FollowUpSync.stop(app);
    }

    private static Notification build(Context context, AlertInfo a, String channel, boolean fullScreen, boolean insistent, boolean nameOnLock) {
        String title = !AlertInfo.blank(a.leadName) ? a.heading(true) : (AlertInfo.blank(a.title) ? a.heading(false) : a.title);
        String text = bodyText(a);
        boolean quiet = AlertChannels.QUIET.equals(channel);
        // The lock screen sees only this: no customer details unless the person allowed names, never a number.
        Notification publicVersion = new NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(a.heading(nameOnLock))
            .setContentText(a.line().isEmpty() ? context.getString(R.string.alerts_unlock_for_details) : a.line())
            .build();
        NotificationCompat.Builder b = new NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(quiet ? NotificationCompat.PRIORITY_DEFAULT : NotificationCompat.PRIORITY_MAX)
            .setCategory(a.kind == AlertInfo.Kind.NEW_LEAD ? NotificationCompat.CATEGORY_CALL : NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .setOnlyAlertOnce(quiet)
            .setContentIntent(AlertActions.openIntent(context, a))
            .setDeleteIntent(AlertActions.broadcast(context, AlertActions.DISMISSED, a));
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            // Android 7 has no channels: the alert itself carries the alarm sound and vibration.
            AlertSettings s = AlertSettings.load(context);
            if (quiet) {
                b.setSound(null).setVibrate(null);
            } else {
                String key = a.kind == AlertInfo.Kind.NEW_LEAD ? s.leadSound : s.followUpSound;
                b.setSound(AlertChannels.soundUri(context, key), android.media.AudioManager.STREAM_ALARM);
                if (s.vibrate) b.setVibrate(AlertChannels.STRONG_VIBRATION);
            }
        }
        if (a.leadId > 0) b.addAction(0, context.getString(R.string.alerts_call_now), AlertActions.callIntent(context, a));
        b.addAction(0, context.getString(R.string.alerts_snooze, SNOOZE_MINUTES), AlertActions.broadcast(context, AlertActions.SNOOZE, a));
        b.addAction(0, context.getString(R.string.alerts_open), AlertActions.openIntent(context, a));
        if (fullScreen && canUseFullScreen(context)) b.setFullScreenIntent(AlertActions.ringPending(context, a), true);
        Notification n = b.build();
        if (insistent) n.flags |= Notification.FLAG_INSISTENT;
        return n;
    }

    /** "Call · Meta Ads · Project A", or a plain line when there are no details. */
    static String bodyText(AlertInfo a) {
        StringBuilder t = new StringBuilder(a.kind == AlertInfo.Kind.NEW_LEAD ? "" : a.typeLabel());
        String line = a.line();
        if (!line.isEmpty()) {
            if (t.length() > 0) t.append(" · ");
            t.append(line);
        }
        if (t.length() > 0) return t.toString();
        return a.kind == AlertInfo.Kind.NEW_LEAD ? "Call now while they are interested." : "Open the lead to follow up.";
    }

    /** Android 14+ makes full-screen alerts a special permission the person can switch off. */
    public static boolean canUseFullScreen(Context context) {
        if (Build.VERSION.SDK_INT < 34) return true;
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        try {
            return nm != null && nm.canUseFullScreenIntent();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Exact alarms: always below Android 12; on 12 the person allows them; 13+ grants USE_EXACT_ALARM at install. */
    public static boolean canExact(Context context) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = context.getSystemService(AlarmManager.class);
        try {
            return am != null && am.canScheduleExactAlarms();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** A wake-up alarm: exact when allowed, else as close as Android allows. alarmClock shows in the status bar. */
    public static void schedule(Context context, PendingIntent pi, long atMs, boolean exact, PendingIntent alarmClock) {
        AlarmManager am = context.getSystemService(AlarmManager.class);
        if (am == null) return;
        try {
            if (alarmClock != null && canExact(context)) am.setAlarmClock(new AlarmManager.AlarmClockInfo(atMs, alarmClock), pi);
            else if (exact && canExact(context)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
        } catch (RuntimeException e) {
            // SecurityException if exact alarms were taken away a moment ago.
            try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi); } catch (RuntimeException ignored) { }
        }
    }
}
