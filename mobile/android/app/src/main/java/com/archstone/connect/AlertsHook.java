package com.archstone.connect;

import android.content.Context;

/**
 * App 1.6: the shell's calls into the alarm-style alerts (AlertNotifier, AlertChannels, FollowUpSync, AlertSettings).
 * An alert hook must never break app start, sign-in or sign-out, so every call is guarded.
 */
final class AlertsHook {
    private AlertsHook() {}

    /** App start: the alert channels exist and the follow-up sync runs (it asks /auth/me itself, so it is safe signed out). */
    static void appStarted(Context context) {
        Context app = context.getApplicationContext();
        try { AlertChannels.ensure(app); } catch (RuntimeException ignored) { }
        try { FollowUpSync.start(app); } catch (RuntimeException ignored) { }
    }

    /**
     * Sign-out: no alert or reminder of the last person may ring for the next one on a shared phone. clearAll also
     * marks the phone signed out for the alerts and stops the follow-up sync.
     */
    static void signedOut(Context context) {
        try { AlertNotifier.clearAll(context.getApplicationContext()); } catch (RuntimeException ignored) { }
    }

    /** Sign-in: alerts may ring again, the channels are made and the follow-up reminders are planned on the phone. */
    static void signedIn(Context context, SessionInfo session) {
        Context app = context.getApplicationContext();
        if (session != null) {
            try { AlertSettings.setScreenBlocked(app, session.screenBlock); } catch (RuntimeException ignored) { }
        }
        try { FollowUpSync.onSignedIn(app); } catch (RuntimeException ignored) { }
    }

    /** The admin's screenshot rule changed: the ring screen follows it at once. */
    static void screenRule(Context context, boolean block) {
        try { AlertSettings.setScreenBlocked(context.getApplicationContext(), block); } catch (RuntimeException ignored) { }
    }
}
