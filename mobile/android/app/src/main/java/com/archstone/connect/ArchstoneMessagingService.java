package com.archstone.connect;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import java.util.Map;

public class ArchstoneMessagingService extends FirebaseMessagingService {
    static final String EXTRA_LINK = "archstone_link";
    // Version 2 channels are silent: the app plays the sound chosen in the CRM itself (see AlertSound).
    // Android never lets an app change a channel's sound once made, hence new channel ids.
    private static final String CHANNEL = "alerts_v2";
    private static final String LEADS = "new_leads_v2";
    private static final String FOLLOW_UPS = "follow_ups_v2";
    private static final String[] OLD_CHANNELS = { "alerts", "new_leads", "follow_ups" };
    private static final String PREFS = "archstone-push";
    private static final String TOKEN = "token";

    static String savedToken(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getString(TOKEN, "");
    }

    static void saveToken(Context context, String token) {
        context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(TOKEN, token).apply();
    }

    @androidx.annotation.RequiresApi(26)
    private static NotificationChannel silent(String id, String name, int importance, boolean vibrate) {
        NotificationChannel channel = new NotificationChannel(id, name, importance);
        channel.setSound(null, null);
        channel.enableVibration(vibrate);
        channel.setDescription("The sound is the one chosen in the CRM (My Account, Notification sounds).");
        return channel;
    }

    static void createChannel(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(silent(CHANNEL, "General alerts", NotificationManager.IMPORTANCE_DEFAULT, true));
        manager.createNotificationChannel(silent(LEADS, "New leads", NotificationManager.IMPORTANCE_HIGH, true));
        manager.createNotificationChannel(silent(FOLLOW_UPS, "Follow-up reminders", NotificationManager.IMPORTANCE_HIGH, true));
        for (String old : OLD_CHANNELS) manager.deleteNotificationChannel(old);
    }

    private static String channelFor(String kind) {
        if ("new_lead".equals(kind)) return LEADS;
        if ("followup".equals(kind) || "overdue".equals(kind) || "team".equals(kind)) return FOLLOW_UPS;
        return CHANNEL;
    }

    @Override
    public void onNewToken(@NonNull String token) {
        saveToken(this, token);
    }

    @Override
    public void onMessageReceived(@NonNull RemoteMessage message) {
        Map<String, String> data = message.getData();
        // App 1.6: new-lead and follow-up alerts ring on the strong alert channels (full screen, alarm sound, 60 s,
        // snooze); everything else goes on below exactly as in 1.5. A failure there falls through to the banner.
        try {
            if (AlertPush.handle(this, data)) return;
        } catch (RuntimeException e) {
            // The plain banner below still shows the alert.
        }
        createChannel(this);

        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(EXTRA_LINK, data.get("link"));
        int id = (int) System.currentTimeMillis();
        PendingIntent tap = PendingIntent.getActivity(this, id, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // The pop-up banner and vibration stay as before; only the phone's own sound is left out, because the app plays
        // the CRM's chosen sound. Android 8+: the silent channel does that. Android 7: no sound set on the alert itself.
        String channel = channelFor(data.get("kind"));
        NotificationCompat.Builder alert = new NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(data.get("title"))
            .setContentText(data.get("body"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(tap);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) alert.setSound(null).setVibrate(new long[] { 0, 250, 150, 250 });
        getSystemService(NotificationManager.class).notify(id, alert.build());
        // The sound chosen in the CRM for this kind of alert. Runs on Firebase's background thread.
        AlertSound.play(this, data);
    }
}
