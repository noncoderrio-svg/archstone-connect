package com.archstone.connect;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The strong alert channels (ported from the native app's alerts/AlertChannels.kt). New leads and due follow-ups ring
 * on the ALARM audio stream with a long vibration, like an incoming call; during quiet hours (or when the CRM says no
 * sound) they arrive on a silent channel. Android never lets an app change a channel's sound, vibration or Do Not
 * Disturb setting once made, so those are part of the id: a new choice makes a new channel and the old one is deleted.
 */
public final class AlertChannels {
    private AlertChannels() {}

    public static final String LEAD_PREFIX = "lead_urgent_v3_";
    public static final String FOLLOW_UP_PREFIX = "followup_due_v3_";
    public static final String QUIET = "alerts_quiet_v3";

    /** Long, strong buzzes like an incoming call. */
    public static final long[] STRONG_VIBRATION = { 0, 900, 400, 900, 400, 900, 1200 };

    public enum Kind { LEAD, FOLLOW_UP, QUIET }

    /** One channel as plain data, so the rules can be unit-tested. */
    public static final class Spec {
        public final String id;
        public final Kind kind;
        /** The built-in sound key (res/raw/crm_<key>.wav), or null for a silent channel. */
        public final String sound;
        public final long[] vibration;
        public final boolean bypassDnd;

        Spec(String id, Kind kind, String sound, long[] vibration, boolean bypassDnd) {
            this.id = id;
            this.kind = kind;
            this.sound = sound;
            this.vibration = vibration;
            this.bypassDnd = bypassDnd;
        }
    }

    public static final Spec QUIET_SPEC = new Spec(QUIET, Kind.QUIET, null, null, false);

    public static Spec leadSpec(AlertSettings s, boolean dnd) {
        return spec(Kind.LEAD, s.leadSound, s.vibrate, dnd);
    }

    public static Spec followUpSpec(AlertSettings s, boolean dnd) {
        return spec(Kind.FOLLOW_UP, s.followUpSound, s.vibrate, dnd);
    }

    private static Spec spec(Kind kind, String sound, boolean vibrate, boolean dnd) {
        String key = AlertSettings.Sounds.valid(sound, kind == Kind.LEAD ? AlertSettings.Sounds.DEFAULT_LEAD : AlertSettings.Sounds.DEFAULT_FOLLOW_UP);
        String prefix = kind == Kind.LEAD ? LEAD_PREFIX : FOLLOW_UP_PREFIX;
        String id = prefix + key + (vibrate ? "_v" : "_n") + (dnd ? "_d" : "_n");
        // Do Not Disturb is only asked to be bypassed when the person allowed that access; Android ignores it otherwise.
        return new Spec(id, kind, key, vibrate ? STRONG_VIBRATION : null, dnd);
    }

    /** The channels to have for these settings: lead, follow-up, quiet. */
    public static List<Spec> specs(AlertSettings s, boolean dnd) {
        return Arrays.asList(leadSpec(s, dnd), followUpSpec(s, dnd), QUIET_SPEC);
    }

    /** Channel ids of ours that are no longer wanted (an older sound or setting). */
    public static List<String> stale(List<String> existing, List<Spec> wanted) {
        Set<String> keep = new HashSet<>();
        for (Spec w : wanted) keep.add(w.id);
        List<String> out = new ArrayList<>();
        for (String id : existing) {
            if ((id.startsWith(LEAD_PREFIX) || id.startsWith(FOLLOW_UP_PREFIX)) && !keep.contains(id)) out.add(id);
        }
        return out;
    }

    public static int rawSound(String key) {
        if (key == null) return R.raw.crm_ping;
        switch (key) {
            case "chime": return R.raw.crm_chime;
            case "bell": return R.raw.crm_bell;
            case "pop": return R.raw.crm_pop;
            case "visit": return R.raw.crm_visit;
            case "knock": return R.raw.crm_knock;
            case "success": return R.raw.crm_success;
            case "glow": return R.raw.crm_glow;
            default: return R.raw.crm_ping;
        }
    }

    public static Uri soundUri(Context context, String key) {
        return Uri.parse("android.resource://" + context.getPackageName() + "/" + rawSound(key));
    }

    public static boolean dndGranted(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        try {
            return nm != null && nm.isNotificationPolicyAccessGranted();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Makes sure the channels for the current settings exist; returns { lead channel id, follow-up channel id }. */
    public static String[] ensure(Context context) {
        return ensure(context, AlertSettings.load(context));
    }

    public static String[] ensure(Context context, AlertSettings s) {
        boolean dnd = dndGranted(context);
        List<Spec> wanted = specs(s, dnd);
        String[] ids = { wanted.get(0).id, wanted.get(1).id };
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return ids;
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return ids;
        try {
            for (Spec spec : wanted) nm.createNotificationChannel(build(context, spec));
            List<String> existing = new ArrayList<>();
            for (NotificationChannel c : nm.getNotificationChannels()) existing.add(c.getId());
            for (String old : stale(existing, wanted)) nm.deleteNotificationChannel(old);
        } catch (RuntimeException e) {
            // A channel Android refused: the alert still shows on whatever channel exists.
        }
        return ids;
    }

    @androidx.annotation.RequiresApi(26)
    private static NotificationChannel build(Context context, Spec spec) {
        int nameRes = spec.kind == Kind.LEAD ? R.string.alerts_channel_lead
            : spec.kind == Kind.FOLLOW_UP ? R.string.alerts_channel_follow_up : R.string.alerts_channel_quiet;
        int descRes = spec.kind == Kind.LEAD ? R.string.alerts_channel_lead_about
            : spec.kind == Kind.FOLLOW_UP ? R.string.alerts_channel_follow_up_about : R.string.alerts_channel_quiet_about;
        int importance = spec.kind == Kind.QUIET ? NotificationManager.IMPORTANCE_DEFAULT : NotificationManager.IMPORTANCE_HIGH;
        NotificationChannel c = new NotificationChannel(spec.id, context.getString(nameRes), importance);
        c.setDescription(context.getString(descRes));
        // The lock screen shows the public version (no customer details); see AlertNotifier.
        c.setLockscreenVisibility(android.app.Notification.VISIBILITY_PRIVATE);
        if (spec.sound != null) {
            c.setSound(soundUri(context, spec.sound), new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build());
        } else {
            c.setSound(null, null);
        }
        if (spec.vibration != null) {
            c.enableVibration(true);
            c.setVibrationPattern(spec.vibration);
        } else {
            c.enableVibration(false);
        }
        c.enableLights(spec.kind != Kind.QUIET);
        if (spec.kind != Kind.QUIET) c.setLightColor(spec.kind == Kind.LEAD ? Color.RED : Color.YELLOW);
        if (spec.bypassDnd) c.setBypassDnd(true);
        return c;
    }
}
