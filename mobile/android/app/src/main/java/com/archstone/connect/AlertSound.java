package com.archstone.connect;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.webkit.CookieManager;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

/**
 * Plays the sound each person chose in the CRM for a phone alert: a built-in CRM sound (made from the same notes as the
 * browser's, see scripts/render-sounds.ts) or a sound an admin uploaded. Never when the phone is on silent, vibrate or
 * Do Not Disturb, never during the CRM's quiet hours (the CRM then sends "none"), at most once every two seconds, and not
 * while the CRM is open on screen, where the page plays its own sound.
 */
final class AlertSound {
    private AlertSound() {}

    private static final long MIN_GAP_MS = 2000;
    private static final int MAX_UPLOAD_BYTES = 1024 * 1024;
    private static long lastPlayed = 0;

    private static final Map<String, Integer> BUILTIN = new HashMap<>();
    static {
        BUILTIN.put("chime", R.raw.crm_chime);
        BUILTIN.put("pop", R.raw.crm_pop);
        BUILTIN.put("bell", R.raw.crm_bell);
        BUILTIN.put("visit", R.raw.crm_visit);
        BUILTIN.put("knock", R.raw.crm_knock);
        BUILTIN.put("success", R.raw.crm_success);
        BUILTIN.put("ping", R.raw.crm_ping);
        BUILTIN.put("glow", R.raw.crm_glow);
    }

    /** What an older CRM that sends no sound gets: the default for that kind of alert. */
    private static String fallbackFor(String kind) {
        if ("new_lead".equals(kind)) return "builtin:chime";
        if ("message".equals(kind)) return "builtin:pop";
        if ("followup".equals(kind) || "overdue".equals(kind) || "team".equals(kind)) return "builtin:bell";
        return "builtin:ping";
    }

    static void play(Context context, Map<String, String> data) {
        try {
            String choice = data.get("sound");
            if (choice == null || choice.isEmpty()) choice = fallbackFor(data.get("kind"));
            if ("none".equals(choice)) return;
            if (MainActivity.visible) return; // the CRM page on screen plays its own sound
            if (System.currentTimeMillis() - AlertNotifier.lastRingAt < AlertNotifier.RING_MS) return; // a strong alert is ringing (1.6)
            if (!allowedNow(context)) return;
            synchronized (AlertSound.class) {
                long now = System.currentTimeMillis();
                if (now - lastPlayed < MIN_GAP_MS) return;
                lastPlayed = now;
            }
            float volume = volumeOf(data.get("volume"));
            Uri fallback = builtin(context, fallbackFor(data.get("kind")).substring(8));
            if (choice.startsWith("builtin:")) {
                start(context, builtin(context, choice.substring(8)), volume);
            } else if (choice.startsWith("upload:")) {
                File file = uploaded(context, choice.substring(7), data.get("sound_v"), data.get("sound_url"));
                // A file this phone cannot play is removed, and the built-in sound for this alert plays instead.
                if (file == null || !start(context, Uri.fromFile(file), volume)) {
                    if (file != null) file.delete();
                    start(context, fallback, volume);
                }
            }
        } catch (Exception e) {
            // A sound is a bonus; the alert itself has been shown already.
        }
    }

    /** Silent or vibrate mode, or Do Not Disturb: no sound. */
    private static boolean allowedNow(Context context) {
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio != null && audio.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) return false;
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        return nm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M || nm.getCurrentInterruptionFilter() <= NotificationManager.INTERRUPTION_FILTER_ALL;
    }

    private static float volumeOf(String value) {
        try {
            int percent = Integer.parseInt(value == null ? "70" : value);
            return Math.max(0, Math.min(100, percent)) / 100f;
        } catch (NumberFormatException e) {
            return 0.7f;
        }
    }

    private static Uri builtin(Context context, String key) {
        Integer raw = BUILTIN.get(key);
        return Uri.parse("android.resource://" + context.getPackageName() + "/" + (raw == null ? R.raw.crm_ping : raw));
    }

    /** True when it started playing. The player is always released, even when the file cannot be played. */
    private static boolean start(Context context, Uri uri, float volume) {
        MediaPlayer player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build());
            player.setDataSource(context, uri);
            player.setVolume(volume, volume);
            player.setOnCompletionListener(MediaPlayer::release);
            player.setOnErrorListener((mp, what, extra) -> { mp.release(); return true; });
            player.prepare();
            player.start();
            return true;
        } catch (Exception e) {
            player.release();
            return false;
        }
    }

    /**
     * An uploaded sound, downloaded once with the person's CRM sign-in and kept on the phone. Only from the company
     * CRM's own address. Kept under its number and version, so a new upload that gets an old number is fetched afresh.
     */
    private static File uploaded(Context context, String id, String version, String url) {
        if (!id.matches("\\d{1,9}") || version == null || !version.matches("[a-f0-9]{1,32}")) return null;
        if (url == null || !MainActivity.isCrmAddress(url)) return null;
        File dir = new File(context.getFilesDir(), "crm-sounds");
        File file = new File(dir, id + "-" + version + ".snd");
        if (file.isFile() && file.length() > 0) return file;
        HttpURLConnection conn = null;
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return null;
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) conn.setRequestProperty("Cookie", cookies);
            if (conn.getResponseCode() != 200) return null;
            File part = new File(dir, id + ".part");
            try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[8192];
                int total = 0;
                for (int n; (n = in.read(buffer)) > 0; ) {
                    total += n;
                    if (total > MAX_UPLOAD_BYTES) { out.close(); part.delete(); return null; }
                    out.write(buffer, 0, n);
                }
            }
            if (!part.renameTo(file)) return null;
            // Older versions of this sound are not needed any more.
            File[] old = dir.listFiles((d, name) -> name.startsWith(id + "-") && name.endsWith(".snd") && !name.equals(file.getName()));
            if (old != null) for (File f : old) f.delete();
            return file;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
