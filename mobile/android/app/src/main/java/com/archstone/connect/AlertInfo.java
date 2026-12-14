package com.archstone.connect;

import android.content.Intent;

/**
 * One strong alert (app 1.6, ported from the native app's alerts/AlertInfo.kt). The title and the lead's name are
 * customer details: they stay off the lock screen unless the person allowed names there. An alert never carries the
 * phone number.
 */
public final class AlertInfo {
    /** The three strong alerts. FOLLOW_UP_SOON is the early reminder (rings once, no full screen). */
    public enum Kind { NEW_LEAD, FOLLOW_UP, FOLLOW_UP_SOON }

    public static final int NEW_LEAD_BASE = 410_000_000;
    public static final int TASK_BASE = 420_000_000;
    public static final int LEAD_FOLLOW_BASE = 430_000_000;
    public static final int OTHER_FOLLOW_ID = 440_000_000;
    private static final long ID_SPAN = 10_000_000L;

    public final Kind kind;
    public final long leadId;
    public final long taskId;
    public final String title;
    public final String leadName;
    public final String source;
    public final String project;
    public final String taskType;
    public final String temperature;
    /** Due time (CRM UTC text) for follow-ups. */
    public final String dueAt;
    /** A test alert: nothing is sent to the CRM. */
    public final boolean test;

    public AlertInfo(Kind kind, long leadId, long taskId, String title, String leadName, String source, String project,
                     String taskType, String temperature, String dueAt, boolean test) {
        this.kind = kind;
        this.leadId = Math.max(0, leadId);
        this.taskId = Math.max(0, taskId);
        this.title = title == null ? "" : title;
        this.leadName = leadName;
        this.source = source;
        this.project = project;
        this.taskType = taskType;
        this.temperature = temperature;
        this.dueAt = dueAt;
        this.test = test;
    }

    /** The same alert with the lead's details from the CRM (the ring screen loads them). */
    public AlertInfo withLead(String name, String source, String project, String temperature) {
        return new AlertInfo(kind, leadId, taskId, title, blank(name) ? leadName : name, blank(source) ? this.source : source,
            blank(project) ? this.project : project, taskType, blank(temperature) ? this.temperature : temperature, dueAt, test);
    }

    public boolean hot() {
        return "hot".equalsIgnoreCase(temperature);
    }

    /**
     * Same lead (or task) = same notification, so a repeat replaces it instead of stacking. The ranges never overlap:
     * new leads 410M+, follow-ups by task 420M+, follow-ups known only by their lead 430M+, the rest share 440M.
     */
    public int notificationId() {
        if (kind == Kind.NEW_LEAD) return NEW_LEAD_BASE + (int) (leadId % ID_SPAN);
        if (taskId > 0) return TASK_BASE + (int) (taskId % ID_SPAN);
        if (leadId > 0) return LEAD_FOLLOW_BASE + (int) (leadId % ID_SPAN);
        return OTHER_FOLLOW_ID;
    }

    /** Every id an alert notification can have (sign-out clears them all). */
    public static boolean isAlertId(int id) {
        return id >= NEW_LEAD_BASE && id <= OTHER_FOLLOW_ID;
    }

    /** The key used so a push and a local alarm for the same thing don't ring twice. */
    public String ringKey() {
        if (kind == Kind.NEW_LEAD) return "lead_" + leadId;
        if (taskId > 0) return "task_" + taskId;
        return "task_lead" + leadId;
    }

    /** "Meta Ads · Project A", never the phone number. */
    public String line() {
        StringBuilder b = new StringBuilder();
        if (!blank(source)) b.append(source.trim());
        if (!blank(project)) {
            if (b.length() > 0) b.append(" · ");
            b.append(project.trim());
        }
        return b.toString();
    }

    /** What the ring screen and the notification say, with or without the customer's name. */
    public String heading(boolean withName) {
        String name = withName && !blank(leadName) ? leadName.trim() : null;
        switch (kind) {
            case NEW_LEAD: return name != null ? "New lead: " + name : "New lead";
            case FOLLOW_UP: return name != null ? "Follow-up due: " + name : "Follow-up due";
            default: return name != null ? "Follow-up soon: " + name : "Follow-up soon";
        }
    }

    /**
     * Where the alert opens in the CRM: the lead, with the follow-up as ?task= so the page can point at it
     * (a page that doesn't read it still opens the lead).
     */
    public String link() {
        if (leadId > 0) return "/leads/" + leadId + (taskId > 0 ? "?task=" + taskId : "");
        return kind == Kind.NEW_LEAD ? "/leads" : "/followups";
    }

    /** "Call" from the task type "call", for the screen. */
    public String typeLabel() {
        if (blank(taskType)) return "";
        String t = taskType.trim().replace('_', ' ');
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    // ---- Carried in intents (notification buttons, alarms, the ring screen) ----

    private static final String P = "com.archstone.connect.alerts.";
    private static final String X_KIND = P + "kind";
    private static final String X_LEAD = P + "lead";
    private static final String X_TASK = P + "task";
    private static final String X_TITLE = P + "title";
    private static final String X_NAME = P + "name";
    private static final String X_SOURCE = P + "source";
    private static final String X_PROJECT = P + "project";
    private static final String X_TYPE = P + "type";
    private static final String X_TEMP = P + "temp";
    private static final String X_DUE = P + "due";
    private static final String X_TEST = P + "test";

    public Intent putInto(Intent i) {
        return i.putExtra(X_KIND, kind.name()).putExtra(X_LEAD, leadId).putExtra(X_TASK, taskId).putExtra(X_TITLE, title)
            .putExtra(X_NAME, leadName).putExtra(X_SOURCE, source).putExtra(X_PROJECT, project).putExtra(X_TYPE, taskType)
            .putExtra(X_TEMP, temperature).putExtra(X_DUE, dueAt).putExtra(X_TEST, test);
    }

    public static AlertInfo from(Intent i) {
        if (i == null) return null;
        Kind kind = kindOf(i.getStringExtra(X_KIND));
        if (kind == null) return null;
        return new AlertInfo(kind, i.getLongExtra(X_LEAD, 0), i.getLongExtra(X_TASK, 0), i.getStringExtra(X_TITLE),
            i.getStringExtra(X_NAME), i.getStringExtra(X_SOURCE), i.getStringExtra(X_PROJECT), i.getStringExtra(X_TYPE),
            i.getStringExtra(X_TEMP), i.getStringExtra(X_DUE), i.getBooleanExtra(X_TEST, false));
    }

    static Kind kindOf(String name) {
        if (name == null) return null;
        for (Kind k : Kind.values()) if (k.name().equals(name)) return k;
        return null;
    }
}
