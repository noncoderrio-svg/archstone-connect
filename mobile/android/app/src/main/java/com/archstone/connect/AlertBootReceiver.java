package com.archstone.connect;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Alarms are lost when the phone restarts, the app is updated or the clock or time zone changes: they are set again
 * from the kept list at once (works offline), then one CRM sync runs. Only Android's own protected broadcasts.
 */
public class AlertBootReceiver extends BroadcastReceiver {
    static final Set<String> SYSTEM_ACTIONS = new HashSet<>(Arrays.asList(
        Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
        Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
        "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"));

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent.getAction() != null && SYSTEM_ACTIONS.contains(intent.getAction())) restore(context, goAsync());
    }

    /**
     * Alarms back from the kept list, then one CRM sync (at most once a minute, whatever asks). The receiver stays
     * alive (goAsync) until the sync is over, which has a 25 s limit, so Android neither kills the process nor cuts its
     * network halfway. pending is finished in every case.
     */
    static void restore(Context context, PendingResult pending) {
        Runnable done = () -> { if (pending != null) { try { pending.finish(); } catch (RuntimeException ignored) { } } };
        try {
            if (!FollowUpSync.allowBroadcast(context, System.currentTimeMillis())) { done.run(); return; }
            if (!AlertHttp.signedIn(context)) { FollowUpSync.stop(context); done.run(); return; }
            try { AlertChannels.ensure(context); } catch (RuntimeException ignored) { }
            try { FollowUpAlarms.reschedule(context); } catch (RuntimeException ignored) { }
            FollowUpSync.start(context, false, done, FollowUpSync.BROADCAST_BUDGET_MS);
        } catch (RuntimeException e) {
            done.run();
        }
    }
}
