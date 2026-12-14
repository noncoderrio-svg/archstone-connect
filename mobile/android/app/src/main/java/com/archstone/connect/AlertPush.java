package com.archstone.connect;

import android.content.Context;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The hook for ArchstoneMessagingService (ported from the native app's AlertPush in alerts/AlertInfo.kt): new-lead and
 * follow-up pushes become strong alerts. The server (server/services/fcm.ts) sends, all as strings: alert = new_lead |
 * follow_up | other, lead_id (or ''), task_id (or ''; older servers leave it out), sent_ms, plus the old title, body
 * (always generic), link, kind, sound, volume.
 *
 * A follow-up push is matched to this phone's own alarm for the same task (by task_id, else the lead's soonest kept
 * task), so both use one notification and one ring key and the person hears it once. While the phone's own alarm for
 * that task is still to come, the server's early push is only the quiet "soon" reminder (no full screen).
 */
public final class AlertPush {
    private AlertPush() {}

    /** A push older than this arrived late (phone was off): it is shown, but doesn't ring. */
    public static final long STALE_MS = 15 * 60 * 1000L;

    /** What the app should do with one CRM push. */
    public static final class Decision {
        public final AlertInfo alert;
        public final boolean ring;
        public final String why;

        Decision(AlertInfo alert, boolean ring, String why) {
            this.alert = alert;
            this.ring = ring;
            this.why = why;
        }
    }

    static long number(String s) {
        if (s == null) return 0;
        try {
            long v = Long.parseLong(s.trim());
            return v > 0 ? v : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Pure: null for a push that is not a strong alert (shown as before). */
    public static Decision decide(Map<String, String> data, long nowMs, List<FollowUpAlarms.Task> kept) {
        if (data == null) return null;
        String cls = data.get("alert");
        AlertInfo.Kind kind;
        if ("new_lead".equals(cls)) kind = AlertInfo.Kind.NEW_LEAD;
        else if ("follow_up".equals(cls)) kind = AlertInfo.Kind.FOLLOW_UP;
        else return null;
        long leadId = number(data.get("lead_id"));
        long taskId = number(data.get("task_id"));
        FollowUpAlarms.Task task = null;
        if (kind != AlertInfo.Kind.NEW_LEAD && kept != null) {
            if (taskId > 0) {
                for (FollowUpAlarms.Task t : kept) if (t.id == taskId) { task = t; break; }
            } else if (leadId > 0) {
                long best = Long.MAX_VALUE;
                for (FollowUpAlarms.Task t : kept) {
                    long due = AlertTime.parse(t.dueAt);
                    if (t.leadId == leadId && due >= 0 && due < best) { best = due; task = t; }
                }
            }
            if (taskId <= 0 && task != null) taskId = task.id;
            // The phone's own alarm for this task is still ahead: the early push only reminds, it doesn't take over.
            long due = task == null ? -1 : AlertTime.parse(task.dueAt);
            if (!"overdue".equals(data.get("kind")) && due > nowMs) kind = AlertInfo.Kind.FOLLOW_UP_SOON;
        }
        if (leadId <= 0 && task != null) leadId = task.leadId;
        String title = data.get("title");
        if (title == null) title = "";
        if (title.length() > 200) title = title.substring(0, 200);
        AlertInfo alert = new AlertInfo(kind, leadId, taskId, title, task == null ? null : task.leadName, null,
            task == null ? null : task.projectName, task == null ? null : task.type, task == null ? null : task.temperature,
            task == null ? null : task.dueAt, false);
        long sent = number(data.get("sent_ms"));
        if (sent > 0 && nowMs - sent > STALE_MS) return new Decision(alert, false, "late");
        // The CRM says no sound (the person switched sounds off, or company quiet hours).
        if ("none".equals(data.get("sound"))) return new Decision(alert, false, "sound off in the CRM");
        return new Decision(alert, true, "ok");
    }

    /** Called first in onMessageReceived. Returns false for other pushes, which the service shows as before. */
    public static boolean handle(Context context, Map<String, String> data) {
        List<FollowUpAlarms.Task> kept;
        try {
            kept = FollowUpAlarms.cached(context);
        } catch (RuntimeException e) {
            kept = Collections.emptyList();
        }
        Decision d = decide(data, System.currentTimeMillis(), kept);
        if (d == null) return false;
        // Signed out on this phone (a sign-out the server never heard of while offline, or an ended session): the
        // last person's lead alert is dropped, neither rung nor shown, so the next person never sees it.
        if (!AlertHttp.signedIn(context)) return true;
        try {
            // The ring follows the sound the person chose in the CRM for this kind of alert (built-in sounds only).
            AlertSettings.followCrmSound(context, d.alert.kind, data.get("sound"));
            if (d.alert.kind != AlertInfo.Kind.NEW_LEAD) FollowUpSync.requestNow(context);
            // False when Android would not show it (notifications off): the 1.5 banner and CRM sound run instead.
            return AlertNotifier.show(context, d.alert, d.ring);
        } catch (RuntimeException e) {
            return false;
        }
    }
}
