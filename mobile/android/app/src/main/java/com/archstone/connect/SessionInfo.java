package com.archstone.connect;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * App 1.6: who is signed in to the CRM in this app, read from GET /api/auth/me (or the page's signedIn() call).
 * Plain Java with no Android calls, so the rules are checked on the laptop (SessionInfoTest, PermissionsListTest).
 * Parsing the JSON is done by {@link AppSession}; this class only holds the facts and the rules built on them.
 */
final class SessionInfo {
    /** Roles call sync never covers: admins are never tracked (the same list as call sync's CallSyncAudience). */
    static final Set<String> NOT_TRACKED = Collections.unmodifiableSet(new HashSet<>(java.util.Arrays.asList("admin", "super_admin", "superadmin", "owner")));

    final int userId;
    final String role;
    /** The company's feature switches (Settings, Features). A switch the server did not send counts as on. */
    final Map<String, Boolean> features;
    /** The person's permissions (user.permissions). Null when the source did not say: then every action counts as allowed. */
    final Set<String> permissions;
    /** The server's callSync block. Null fields mean an older server that does not send it. */
    final Boolean callSyncApplies;
    final Boolean recordingsEnabled;
    final Boolean recordingsForMe;
    final String recordingsReason;
    final String callSyncReason;
    final String notice;
    /** The admin's screenshot switch (screen.block). True unless the CRM said false. */
    final boolean screenBlock;

    SessionInfo(int userId, String role, Map<String, Boolean> features, Set<String> permissions, Boolean callSyncApplies,
                Boolean recordingsEnabled, Boolean recordingsForMe, String recordingsReason, String callSyncReason, String notice,
                boolean screenBlock) {
        this.userId = userId;
        this.role = role == null ? "" : role.trim();
        this.features = features == null ? new HashMap<>() : features;
        this.permissions = permissions;
        this.callSyncApplies = callSyncApplies;
        this.recordingsEnabled = recordingsEnabled;
        this.recordingsForMe = recordingsForMe;
        this.recordingsReason = recordingsReason == null ? "" : recordingsReason;
        this.callSyncReason = callSyncReason == null ? "" : callSyncReason;
        this.notice = notice == null ? "" : notice;
        this.screenBlock = screenBlock;
    }

    /** Whether the administrator has this part of the CRM switched on. Missing = on (an older server). */
    boolean on(String feature) {
        Boolean v = features.get(feature);
        return v == null || v;
    }

    /** Whether the person may do this. Unknown permissions (the source did not send them) count as allowed. */
    boolean can(String action) {
        return permissions == null || permissions.contains(action);
    }

    /** An employee: signed in with a role call sync covers. Admins, owners and super-admins are not. */
    boolean isEmployee() {
        return !role.isEmpty() && !NOT_TRACKED.contains(role.toLowerCase(Locale.ROOT));
    }

    /**
     * Call sync and call recording set-up apply to this person: an employee, Calls switched on, and the server's own
     * callSync.applies (when it sends one). The role rule holds even if a server ever said otherwise.
     */
    boolean callSyncVisible() {
        if (!isEmployee()) return false;
        if (!on("calls")) return false;
        return callSyncApplies == null || callSyncApplies;
    }

    /** Recordings are uploaded for this person. Calls may still sync when this is false. */
    boolean recordingsOn() {
        if (recordingsForMe != null) return recordingsForMe;
        return recordingsEnabled == null || recordingsEnabled;
    }

    /** The line shown when recording upload is off. */
    String recordingsOffLine() {
        if (!recordingsReason.isEmpty()) return recordingsReason;
        if (recordingsEnabled != null && !recordingsEnabled) return "Recording upload is off (admin).";
        return "Recording upload is off for you.";
    }
}
