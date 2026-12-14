package com.archstone.connect;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Brings the person's follow-ups to the phone and sets their alarms (ported from the native app's
 * alerts/FollowUpSync.kt): on app start and sign-in (SHELL calls {@link #start}), on a follow-up push, about every
 * 15 minutes while the phone is awake, and after a restart. The same endpoints the web uses, no new server API:
 * GET /api/followups?view=today&owner=<me> and ?view=upcoming&owner=<me>&due_to=<UTC>.
 * No WorkManager here: a non-waking inexact AlarmManager repeat (gentle on the battery) plus the pushes and the
 * phone's own exact alarms for each follow-up.
 */
public final class FollowUpSync {
    private FollowUpSync() {}

    public enum Outcome { SYNCED, SIGNED_OUT, FAILED }

    static final String ACTION_PERIODIC = "com.archstone.connect.alerts.FOLLOW_UP_SYNC";
    private static final long MIN_GAP_MS = 15_000L;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    /** A forced sync (sign-in) asked for while one was running. */
    private static final AtomicBoolean RERUN = new AtomicBoolean(false);
    /** Time for one sync (three calls) in the app. */
    static final long RUN_BUDGET_MS = 60_000L;
    /** Time for one sync started by a broadcast (restart, the 15-minute repeat): well inside Android's limit. */
    static final long BROADCAST_BUDGET_MS = 25_000L;
    private static volatile long lastRun = 0;

    /** Fetches and schedules, with the usual time limits. Blocking: never on the main thread. */
    public static Outcome run(Context context) {
        return run(context, System.currentTimeMillis() + RUN_BUDGET_MS);
    }

    /**
     * Fetches and schedules, done by deadlineMs. Signed out = alarms cleared; offline = the kept alarms stay. A sign-in
     * or sign-out that happens while this runs wins: this run's result is then dropped, so it can neither bring the last
     * person's alarms back nor sign out the person who just signed in. Blocking: never on the main thread.
     */
    static Outcome run(Context context, long deadlineMs) {
        Context app = context.getApplicationContext();
        int generation = AlertHttp.generation(app);
        // Signed out on this phone: nothing to fetch until someone signs in (which starts a new sync).
        if (AlertHttp.signedOutSeen(app)) return Outcome.SIGNED_OUT;
        // No sign-in cookie readable right now (no WebView yet, or not written to disk): the CRM cannot be asked, and a
        // 401 without the cookie would not mean the person signed out. The kept alarms stay.
        if (!AlertHttp.hasSessionCookie()) return Outcome.FAILED;
        try {
            AlertHttp.Reply me = AlertHttp.get("/api/auth/me", deadlineMs);
            if (me.status == 401) return signedOut(app, generation);
            if (!me.ok()) return Outcome.FAILED;
            JSONObject meJson = new JSONObject(me.body);
            JSONObject user = meJson.optJSONObject("user");
            if (user == null || user.optLong("id", 0) <= 0) return signedOut(app, generation);
            JSONObject screen = meJson.optJSONObject("screen");
            String owner = String.valueOf(user.optLong("id"));
            String until = AlertTime.toDb(System.currentTimeMillis() + FollowUpAlarms.Planner.HORIZON_MS);
            AlertHttp.Reply today = AlertHttp.get("/api/followups?view=today&owner=" + enc(owner), deadlineMs);
            AlertHttp.Reply upcoming = AlertHttp.get("/api/followups?view=upcoming&owner=" + enc(owner) + "&due_to=" + enc(until), deadlineMs);
            if (today.status == 401 || upcoming.status == 401) return signedOut(app, generation);
            if (!today.ok() || !upcoming.ok()) return Outcome.FAILED;
            List<FollowUpAlarms.Task> tasks = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            for (String body : new String[] { today.body, upcoming.body }) {
                JSONArray rows = new JSONObject(body).optJSONArray("tasks");
                if (rows == null) continue;
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    FollowUpAlarms.Task t = row == null ? null : FollowUpAlarms.Task.of(row);
                    if (t != null && seen.add(t.id)) tasks.add(t);
                }
            }
            // The same lock as sign-out (AlertNotifier.clearAll): a sign-out either comes first and this is dropped,
            // or comes after and clears what this set.
            synchronized (AlertNotifier.class) {
                if (AlertHttp.generation(app) != generation || AlertHttp.signedOutSeen(app)) return Outcome.FAILED;
                AlertHttp.setSignedIn(app, true);
                AlertSettings.setScreenBlocked(app, screen == null || screen.optBoolean("block", true));
                FollowUpAlarms.update(app, tasks);
            }
            return Outcome.SYNCED;
        } catch (Exception e) {
            return Outcome.FAILED;
        }
    }

    /** The CRM said 401: the same full clean-up as a sign-out, unless a sign-in or sign-out happened meanwhile. */
    private static Outcome signedOut(Context app, int generation) {
        AlertNotifier.clearAllIf(app, generation);
        return Outcome.SIGNED_OUT;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }

    /** Signed in, or the app opened: the repeat is set and one sync runs now. Safe to call often. */
    public static void start(Context context) {
        start(context, false, null, RUN_BUDGET_MS);
    }

    /** As {@link #start(Context)}, for a broadcast: done runs when the sync is over, within budgetMs. */
    static void start(Context context, boolean force, Runnable done, long budgetMs) {
        Context app = context.getApplicationContext();
        AlarmManager am = app.getSystemService(AlarmManager.class);
        if (am != null) {
            try {
                am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                    AlarmManager.INTERVAL_FIFTEEN_MINUTES, periodic(app));
            } catch (RuntimeException ignored) {
                // Android refused the repeat; pushes and the boot receiver still sync.
            }
        }
        request(app, force, done, budgetMs);
    }

    /**
     * The page says someone signed in (SHELL's signedIn() bridge call, confirmed with the CRM): alerts may ring again,
     * the channels are made, and the follow-up alarms are fetched for this person. This sync is never skipped: a sync
     * already running (perhaps for the last person) is followed by one more.
     */
    public static void onSignedIn(Context context) {
        Context app = context.getApplicationContext();
        AlertHttp.markSignedIn(app);
        try { AlertChannels.ensure(app); } catch (RuntimeException ignored) { }
        start(app, true, null, RUN_BUDGET_MS);
    }

    /** A sync soon, on a worker thread (follow-up push, snooze, restart). At most one at a time, 15 s apart. */
    public static void requestNow(Context context) {
        request(context.getApplicationContext(), false, null, RUN_BUDGET_MS);
    }

    static void requestNow(Context context, Runnable done) {
        request(context.getApplicationContext(), false, done, BROADCAST_BUDGET_MS);
    }

    /**
     * One sync on the worker. Not forced: skipped when one ran in the last 15 s or one is running. Forced (sign-in):
     * runs now, or once more right after the one running. done runs after this request's own sync (or at once when
     * skipped), never after a later one, so a broadcast's goAsync ends in time.
     */
    private static void request(Context app, boolean force, Runnable done, long budgetMs) {
        long now = SystemClock.elapsedRealtime();
        if (!force && lastRun > 0 && now - lastRun < MIN_GAP_MS) {
            if (done != null) done.run();
            return;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            if (force) RERUN.set(true);
            if (done != null) done.run();
            return;
        }
        lastRun = now;
        try {
            WORKER.execute(() -> {
                try {
                    run(app, System.currentTimeMillis() + budgetMs);
                } catch (RuntimeException ignored) {
                    // run() catches its own; nothing may stop the loop below.
                } finally {
                    if (done != null) done.run();
                }
                // A sign-in came while that ran: once more, for the person now signed in.
                for (;;) {
                    if (RERUN.getAndSet(false)) {
                        lastRun = SystemClock.elapsedRealtime();
                        try { run(app, System.currentTimeMillis() + RUN_BUDGET_MS); } catch (RuntimeException ignored) { }
                        continue;
                    }
                    RUNNING.set(false);
                    if (RERUN.get() && RUNNING.compareAndSet(false, true)) continue;
                    break;
                }
            });
        } catch (RuntimeException e) {
            RUNNING.set(false);
            if (done != null) done.run();
        }
    }

    /** Signed out: stop syncing and drop every alarm. */
    public static void stop(Context context) {
        Context app = context.getApplicationContext();
        AlarmManager am = app.getSystemService(AlarmManager.class);
        PendingIntent pi = periodic(app);
        if (am != null) am.cancel(pi);
        pi.cancel();
        FollowUpAlarms.clear(app);
    }

    private static PendingIntent periodic(Context context) {
        Intent i = new Intent(context, Receiver.class).setAction(ACTION_PERIODIC);
        return PendingIntent.getBroadcast(context, 7301, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Minimum time between syncs asked for by a system broadcast (see AlertBootReceiver). */
    public static final long BROADCAST_GAP_MS = 60_000L;

    /** For broadcasts: true (and remembered) when none ran in the last minute, so a flood can't hammer the CRM. */
    public static synchronized boolean allowBroadcast(Context context, long nowMs) {
        long last = AlertSettings.prefs(context).getLong("followup_sync_broadcast_at", 0L);
        if (!allowedAfter(last, nowMs)) return false;
        AlertSettings.prefs(context).edit().putLong("followup_sync_broadcast_at", nowMs).apply();
        return true;
    }

    /** Pure rule for {@link #allowBroadcast}: a clock set backwards also allows one. */
    static boolean allowedAfter(long last, long nowMs) {
        return !(last > nowMs - BROADCAST_GAP_MS && last <= nowMs);
    }

    /** The 15-minute repeat (not exported: only this app's own alarm can send it). */
    public static class Receiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!ACTION_PERIODIC.equals(intent.getAction())) return;
            if (!AlertHttp.signedIn(context)) { stop(context); return; }
            PendingResult pending = goAsync();
            requestNow(context, pending::finish);
        }
    }
}
