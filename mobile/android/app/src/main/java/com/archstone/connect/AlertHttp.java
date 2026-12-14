package com.archstone.connect;

import android.content.Context;
import android.webkit.CookieManager;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * The alerts' few calls to the company CRM, with the person's own sign-in (the WebView's cookie, the same way
 * AlertSound fetches an uploaded sound). Only ever to the company CRM's address (call sync's DEFAULT_SERVER, the
 * address MainActivity.isCrmAddress accepts). Never on the main thread.
 */
final class AlertHttp {
    private AlertHttp() {}

    static final String SESSION_COOKIE = "archstone_session";
    private static final int MAX_BODY = 2 * 1024 * 1024;

    static final class Reply {
        final int status;
        final String body;

        Reply(int status, String body) {
            this.status = status;
            this.body = body;
        }

        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    static String server() {
        String s = com.archstone.callsync.BuildConfig.DEFAULT_SERVER;
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    static String cookies() {
        try {
            return CookieManager.getInstance().getCookie(server());
        } catch (RuntimeException e) {
            return null; // no WebView on this phone right now
        }
    }

    /** True when the CRM's sign-in cookie is on the phone (it is removed when the person signs out). */
    static boolean hasSessionCookie() {
        String c = cookies();
        if (c == null) return false;
        for (String part : c.split(";")) {
            String p = part.trim();
            if (p.startsWith(SESSION_COOKIE + "=") && p.length() > SESSION_COOKIE.length() + 1) return true;
        }
        return false;
    }

    private static final String KEY_SIGNED_IN = "signed_in";
    /** A sign-out was seen (the page's signedOut(), or the CRM answered 401). It wins over the cookie. */
    private static final String KEY_SIGNED_OUT = "signed_out_seen";
    /** Goes up on every sign-in and sign-out, so work that started before one can tell its result is stale. */
    private static final String KEY_GENERATION = "session_generation";

    /**
     * True while someone is signed in on this phone. A sign-out seen since the last confirmed sign-in always wins,
     * whatever cookie is left (a revoked session, or a sign-out sent while offline). Otherwise: the sign-in cookie, or
     * the page said so (SHELL's signedIn bridge call, or a successful sync). The second covers a cookie not yet written
     * to disk when Android stopped the app.
     */
    static boolean signedIn(Context context) {
        if (AlertSettings.prefs(context).getBoolean(KEY_SIGNED_OUT, false)) return false;
        if (hasSessionCookie()) return true;
        return AlertSettings.prefs(context).getBoolean(KEY_SIGNED_IN, false);
    }

    /** True after a sign-out until the next confirmed sign-in. */
    static boolean signedOutSeen(Context context) {
        return AlertSettings.prefs(context).getBoolean(KEY_SIGNED_OUT, false);
    }

    static int generation(Context context) {
        return AlertSettings.prefs(context).getInt(KEY_GENERATION, 0);
    }

    static void setSignedIn(Context context, boolean on) {
        AlertSettings.prefs(context).edit().putBoolean(KEY_SIGNED_IN, on).apply();
    }

    /** Sign-out (page or CRM 401). Same lock as AlertNotifier.clearAll and FollowUpSync's results. */
    static void markSignedOut(Context context) {
        synchronized (AlertNotifier.class) {
            AlertSettings.prefs(context).edit().putBoolean(KEY_SIGNED_IN, false).putBoolean(KEY_SIGNED_OUT, true)
                .putInt(KEY_GENERATION, generation(context) + 1).commit();
        }
    }

    /** A sign-in the CRM confirmed (or the CRM page reported): the sign-out mark goes and alerts may ring again. */
    static void markSignedIn(Context context) {
        synchronized (AlertNotifier.class) {
            AlertSettings.prefs(context).edit().putBoolean(KEY_SIGNED_IN, true).putBoolean(KEY_SIGNED_OUT, false)
                .putInt(KEY_GENERATION, generation(context) + 1).commit();
        }
    }

    static Reply get(String path) throws java.io.IOException {
        return send("GET", path, null, 0);
    }

    /** A GET that must be over by deadlineMs (wall clock), so a broadcast's work ends in time. */
    static Reply get(String path, long deadlineMs) throws java.io.IOException {
        return send("GET", path, null, deadlineMs);
    }

    static Reply post(String path, String json) throws java.io.IOException {
        return send("POST", path, json, 0);
    }

    private static Reply send(String method, String path, String json, long deadlineMs) throws java.io.IOException {
        String url = server() + path;
        if (!MainActivity.isCrmAddress(url)) throw new java.io.IOException("Not the company CRM.");
        int connectMs = 8000, readMs = 10000;
        if (deadlineMs > 0) {
            long left = deadlineMs - System.currentTimeMillis();
            if (left < 2000) throw new java.io.IOException("Out of time.");
            // Connect and read together stay inside what is left.
            connectMs = (int) Math.min(connectMs, left / 2);
            readMs = (int) Math.min(readMs, left / 2);
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Origin", server());
            String cookies = cookies();
            if (cookies != null) conn.setRequestProperty("Cookie", cookies);
            if (json != null) {
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = conn.getOutputStream()) { out.write(bytes); }
            }
            int status = conn.getResponseCode();
            InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            return new Reply(status, in == null ? "" : read(in));
        } finally {
            conn.disconnect();
        }
    }

    private static String read(InputStream in) throws java.io.IOException {
        try (InputStream s = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            for (int n; (n = s.read(buf)) > 0; ) {
                total += n;
                if (total > MAX_BODY) throw new java.io.IOException("Answer too large.");
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        }
    }
}
