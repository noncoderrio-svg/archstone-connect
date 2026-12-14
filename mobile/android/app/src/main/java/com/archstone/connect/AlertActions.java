package com.archstone.connect;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Notification buttons that need no screen (Snooze, dismiss, the 60-second settle, a snoozed alert ringing again),
 * ported from the native app's alerts/AlertActions.kt. "Call now" and "Open" go through AlertActivity, because
 * Android 12+ doesn't let a receiver open a screen. Not exported: only this app's own notifications and alarms reach it.
 */
public class AlertActions extends BroadcastReceiver {
    public static final String SETTLE = "com.archstone.connect.alerts.SETTLE";
    public static final String DISMISSED = "com.archstone.connect.alerts.DISMISSED";
    public static final String SNOOZE = "com.archstone.connect.alerts.SNOOZE";
    public static final String RING_AGAIN = "com.archstone.connect.alerts.RING_AGAIN";

    private static final ExecutorService NET = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context context, Intent intent) {
        AlertInfo alert = AlertInfo.from(intent);
        String action = intent.getAction();
        if (alert == null || action == null) return;
        // Signed out (or someone else is about to sign in): never ring or re-post an earlier person's lead.
        if (!DISMISSED.equals(action) && !alert.test && !AlertHttp.signedIn(context)) {
            AlertNotifier.cancel(context, alert);
            AlertNotifier.untrack(context, action, alert.notificationId());
            return;
        }
        switch (action) {
            case SETTLE:
                AlertNotifier.settle(context, alert);
                break;
            case DISMISSED: {
                AlarmManager am = context.getSystemService(AlarmManager.class);
                if (am != null) am.cancel(settleIntent(context, alert));
                AlertNotifier.untrack(context, SETTLE, alert.notificationId());
                break;
            }
            case RING_AGAIN:
                AlertNotifier.untrack(context, RING_AGAIN, alert.notificationId());
                AlertNotifier.show(context, alert, true);
                break;
            case SNOOZE:
                snooze(context, alert, goAsync());
                break;
            default:
                break;
        }
    }

    /** Snooze from a notification button or the ring screen (AlertActivity calls this directly). */
    static void snooze(Context context, AlertInfo alert, PendingResult pending) {
        Context app = context.getApplicationContext();
        AlertNotifier.cancel(app, alert);
        if (alert.kind == AlertInfo.Kind.NEW_LEAD || alert.taskId <= 0 || alert.test) {
            ringLater(app, alert);
            if (pending != null) pending.finish();
            return;
        }
        // A follow-up is snoozed in the CRM too (POST /api/tasks/:id/snooze), so every device and the web agree. Only
        // the CRM's own "ok" counts; otherwise this phone rings again itself in 10 minutes.
        try {
            NET.execute(() -> {
                try {
                    AlertHttp.Reply r = AlertHttp.post("/api/tasks/" + alert.taskId + "/snooze", "{\"minutes\":" + AlertNotifier.SNOOZE_MINUTES + "}");
                    if (r.ok() && r.body.contains("\"ok\":true")) FollowUpSync.requestNow(app);
                    else ringLater(app, alert);
                } catch (Exception e) {
                    ringLater(app, alert);
                } finally {
                    if (pending != null) pending.finish();
                }
            });
        } catch (RuntimeException e) {
            ringLater(app, alert);
            if (pending != null) pending.finish();
        }
    }

    private static void ringLater(Context context, AlertInfo alert) {
        long at = System.currentTimeMillis() + AlertNotifier.SNOOZE_MINUTES * 60_000L;
        AlertNotifier.schedule(context, broadcast(context, RING_AGAIN, alert), at, true, null);
        AlertNotifier.track(context, RING_AGAIN, alert.notificationId()); // so sign-out can cancel it
    }

    /** Each alert and action has its own PendingIntent (the data URI makes them distinct). */
    static Uri uri(String action, int id) {
        return Uri.parse("archstone-alert://" + action.substring(action.lastIndexOf('.') + 1) + "/" + id);
    }

    static PendingIntent broadcast(Context context, String action, AlertInfo a) {
        Intent i = a.putInto(new Intent(context, AlertActions.class).setAction(action).setData(uri(action, a.notificationId())));
        return PendingIntent.getBroadcast(context, a.notificationId(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** The PendingIntent made for this action and id (extras don't matter for a match), or null when none is set. */
    static PendingIntent existing(Context context, String action, int notificationId) {
        Intent i = new Intent(context, AlertActions.class).setAction(action).setData(uri(action, notificationId));
        return PendingIntent.getBroadcast(context, notificationId, i, PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent settleIntent(Context context, AlertInfo a) {
        return broadcast(context, SETTLE, a);
    }

    private static PendingIntent activity(Context context, String action, AlertInfo a) {
        Intent i = a.putInto(new Intent(context, AlertActivity.class).setAction(action).setData(uri(action, a.notificationId())))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
        return PendingIntent.getActivity(context, a.notificationId(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent ringPending(Context context, AlertInfo a) {
        return activity(context, AlertActivity.ACTION_RING, a);
    }

    static PendingIntent callIntent(Context context, AlertInfo a) {
        return activity(context, AlertActivity.ACTION_CALL, a);
    }

    static PendingIntent openIntent(Context context, AlertInfo a) {
        return activity(context, AlertActivity.ACTION_OPEN, a);
    }
}
