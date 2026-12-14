package com.archstone.connect;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * This phone's own follow-up alarms (ported from the native app's alerts/FollowUpAlarms.kt). The person's open
 * follow-ups are kept on the phone, so the alarms come back after a restart even offline, and each rings a few minutes
 * early ("soon", once) and at the due time (full ring).
 */
public final class FollowUpAlarms {
    private FollowUpAlarms() {}

    /** A follow-up as kept on the phone for its alarms. */
    public static final class Task {
        public final long id;
        public final long leadId;
        /** CRM UTC text, "YYYY-MM-DD HH:MM:SS". */
        public final String dueAt;
        public final String type;
        public final String leadName;
        public final String projectName;
        public final String temperature;

        public Task(long id, long leadId, String dueAt, String type, String leadName, String projectName, String temperature) {
            this.id = id;
            this.leadId = leadId;
            this.dueAt = dueAt;
            this.type = type == null ? "" : type;
            this.leadName = leadName;
            this.projectName = projectName;
            this.temperature = temperature;
        }

        /** From one row of GET /api/followups, or null when it can't ring (done, no time). */
        static Task of(JSONObject t) {
            long id = t.optLong("id", 0);
            String due = str(t, "due_at");
            if (id <= 0 || AlertTime.parse(due) < 0 || !t.isNull("completed_at")) return null;
            return new Task(id, t.optLong("lead_id", 0), due, str(t, "type"), str(t, "lead_name"), str(t, "project_name"), str(t, "temperature"));
        }

        JSONObject toJson() throws org.json.JSONException {
            return new JSONObject().put("id", id).put("lead_id", leadId).put("due_at", dueAt).put("type", type)
                .put("lead_name", leadName == null ? JSONObject.NULL : leadName)
                .put("project_name", projectName == null ? JSONObject.NULL : projectName)
                .put("temperature", temperature == null ? JSONObject.NULL : temperature);
        }
    }

    static String str(JSONObject o, String key) {
        return o.isNull(key) ? null : o.optString(key, null);
    }

    /** One alarm to set: the early reminder (soon) or the one at the due time. */
    public static final class Planned {
        public final Task task;
        public final long atMs;
        public final boolean soon;

        Planned(Task task, long atMs, boolean soon) {
            this.task = task;
            this.atMs = atMs;
            this.soon = soon;
        }

        /** Stable per task and kind, so setting it again replaces it and cancelling finds it. */
        public int requestCode() {
            return ((int) (task.id % 100_000_000L)) * 2 + (soon ? 0 : 1);
        }
    }

    /** The alarm maths (pure, unit-tested). Epoch milliseconds throughout, so time zones can't shift an alarm. */
    public static final class Planner {
        private Planner() {}

        /** How far ahead alarms are set; the 15-minute sync keeps extending it. */
        public static final long HORIZON_MS = 7L * 24 * 60 * 60 * 1000;
        /** Android limits how many alarms an app may hold; the soonest win. */
        public static final int MAX_ALARMS = 60;

        public static List<Planned> plan(List<Task> tasks, long nowMs, AlertSettings s) {
            long until = nowMs + HORIZON_MS;
            Map<Long, Task> unique = new LinkedHashMap<>();
            for (Task t : tasks) if (!unique.containsKey(t.id)) unique.put(t.id, t);
            List<Planned> out = new ArrayList<>();
            for (Task t : unique.values()) {
                long due = AlertTime.parse(t.dueAt);
                if (due < 0) continue;
                if (s.minutesBefore > 0) out.add(new Planned(t, due - s.minutesBefore * 60_000L, true));
                if (s.atDueTime) out.add(new Planned(t, due, false));
            }
            List<Planned> kept = new ArrayList<>();
            for (Planned p : out) if (p.atMs > nowMs && p.atMs <= until) kept.add(p);
            Collections.sort(kept, (a, b) -> a.atMs != b.atMs ? Long.compare(a.atMs, b.atMs) : Long.compare(a.task.id, b.task.id));
            return kept.size() > MAX_ALARMS ? new ArrayList<>(kept.subList(0, MAX_ALARMS)) : kept;
        }

        /** Request codes that were set before and aren't in the new plan: cancel these. */
        public static Set<Integer> toCancel(Set<Integer> previous, List<Planned> plan) {
            Set<Integer> out = new HashSet<>(previous);
            for (Planned p : plan) out.remove(p.requestCode());
            return out;
        }
    }

    public static AlertInfo alertFor(Task t, boolean soon) {
        return new AlertInfo(soon ? AlertInfo.Kind.FOLLOW_UP_SOON : AlertInfo.Kind.FOLLOW_UP, t.leadId, t.id, "", t.leadName,
            null, t.projectName, t.type, t.temperature, t.dueAt, false);
    }

    // ---- Kept on the phone and set with AlarmManager ----

    private static final String ACTION = "com.archstone.connect.alerts.FOLLOW_UP_ALARM";
    private static final String X_TASK = "com.archstone.connect.alerts.task_id";
    private static final String X_SOON = "com.archstone.connect.alerts.soon";
    private static final String KEY_TASKS = "alarm_tasks";
    private static final String KEY_CODES = "alarm_codes";

    public static synchronized List<Task> cached(Context context) {
        List<Task> out = new ArrayList<>();
        try {
            String raw = AlertSettings.prefs(context).getString(KEY_TASKS, null);
            if (raw == null) return out;
            JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length(); i++) {
                Task t = Task.of(a.getJSONObject(i));
                if (t != null) out.add(t);
            }
        } catch (Exception e) {
            // A damaged list: no alarms until the next sync brings it back.
        }
        return out;
    }

    /** Keeps the tasks and sets their alarms (called after each sync). */
    public static synchronized void update(Context context, List<Task> tasks) {
        JSONArray a = new JSONArray();
        try {
            for (Task t : tasks) a.put(t.toJson());
        } catch (org.json.JSONException e) {
            return;
        }
        AlertSettings.prefs(context).edit().putString(KEY_TASKS, a.toString()).apply();
        reschedule(context);
    }

    /** Sets the alarms again from the kept list (after a restart, a time change, or a settings change). */
    public static synchronized void reschedule(Context context) {
        List<Planned> plan = Planner.plan(cached(context), System.currentTimeMillis(), AlertSettings.load(context));
        Set<Integer> previous = codes(context);
        AlarmManager am = context.getSystemService(AlarmManager.class);
        for (int code : Planner.toCancel(previous, plan)) {
            PendingIntent pi = pending(context, code, null);
            if (am != null) am.cancel(pi);
            pi.cancel();
        }
        Set<String> now = new HashSet<>();
        for (int i = 0; i < plan.size(); i++) {
            Planned p = plan.get(i);
            // The most urgent one is a real alarm clock (shown in the status bar, never delayed by Doze).
            PendingIntent show = i == 0 ? AlertActions.openIntent(context, alertFor(p.task, p.soon)) : null;
            AlertNotifier.schedule(context, pending(context, p.requestCode(), p), p.atMs, true, show);
            now.add(String.valueOf(p.requestCode()));
        }
        AlertSettings.prefs(context).edit().putStringSet(KEY_CODES, now).apply();
    }

    /** Signed out: no alarms, nothing kept. */
    public static synchronized void clear(Context context) {
        AlarmManager am = context.getSystemService(AlarmManager.class);
        for (int code : codes(context)) {
            PendingIntent pi = pending(context, code, null);
            if (am != null) am.cancel(pi);
            pi.cancel();
        }
        AlertSettings.prefs(context).edit().remove(KEY_CODES).remove(KEY_TASKS).apply();
    }

    private static Set<Integer> codes(Context context) {
        Set<Integer> out = new HashSet<>();
        Set<String> raw = AlertSettings.prefs(context).getStringSet(KEY_CODES, null);
        if (raw != null) for (String s : raw) {
            try { out.add(Integer.parseInt(s)); } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    private static PendingIntent pending(Context context, int code, Planned p) {
        Intent i = new Intent(context, FollowUpAlarmReceiver.class).setAction(ACTION).setData(Uri.parse("archstone-alarm://" + code));
        if (p != null) i.putExtra(X_TASK, p.task.id).putExtra(X_SOON, p.soon);
        return PendingIntent.getBroadcast(context, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** A follow-up alarm went off. */
    static void fire(Context context, Intent intent) {
        if (!ACTION.equals(intent.getAction())) return;
        long id = intent.getLongExtra(X_TASK, 0);
        // Signed out since: an earlier person's follow-up never rings.
        if (!AlertHttp.signedIn(context)) { clear(context); return; }
        // Done or moved since: the kept list no longer has it, so stay quiet.
        for (Task t : cached(context)) {
            if (t.id == id) {
                AlertNotifier.show(context, alertFor(t, intent.getBooleanExtra(X_SOON, false)), true);
                return;
            }
        }
    }
}
