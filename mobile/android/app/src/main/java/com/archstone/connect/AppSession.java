package com.archstone.connect;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.CookieManager;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * App 1.6: the signed-in person, kept on the phone so the app's own screens (permissions, call recordings) know who
 * is using it. Comes from GET /api/auth/me, asked with the WebView's own sign-in cookie, only ever at the company
 * CRM's address. Cleared at sign-out. Holds no password and no cookie of its own.
 */
final class AppSession {
    private AppSession() {}

    private static final String PREFS = "archstone-session";
    private static final String KEY = "me";
    private static final String AT = "at";
    private static volatile SessionInfo cached;
    private static volatile boolean loaded;

    /** The person signed in now, or null. */
    static SessionInfo get(Context context) {
        if (!loaded) {
            synchronized (AppSession.class) {
                if (!loaded) {
                    String raw = prefs(context).getString(KEY, null);
                    cached = raw == null ? null : parse(raw);
                    loaded = true;
                }
            }
        }
        return cached;
    }

    /** How long ago the session was last confirmed with the CRM, in ms (Long.MAX_VALUE when never). */
    static long age(Context context) {
        long at = prefs(context).getLong(AT, 0);
        return at == 0 ? Long.MAX_VALUE : System.currentTimeMillis() - at;
    }

    /** Keeps what the CRM said. Returns the parsed session, or null when the body is not a signed-in person. */
    static SessionInfo save(Context context, String body) {
        SessionInfo s = parse(body);
        if (s == null) return null;
        prefs(context).edit().putString(KEY, body).putLong(AT, System.currentTimeMillis()).apply();
        synchronized (AppSession.class) {
            cached = s;
            loaded = true;
        }
        return s;
    }

    static void clear(Context context) {
        prefs(context).edit().clear().apply();
        synchronized (AppSession.class) {
            cached = null;
            loaded = true;
        }
    }

    /**
     * Reads GET /api/auth/me's body, or the page's signedIn() JSON ({role, id, permissions, callSync, features, screen}).
     * Null when nobody is signed in or the text is not understood.
     */
    static SessionInfo parse(String body) {
        try {
            JSONObject j = new JSONObject(body);
            JSONObject user = j.optJSONObject("user");
            String role = user != null ? user.optString("role", "") : j.optString("role", "");
            if (role.isEmpty()) return null;
            int id = user != null ? user.optInt("id", 0) : j.optInt("id", 0);
            JSONArray perms = user != null ? user.optJSONArray("permissions") : j.optJSONArray("permissions");
            Set<String> permissions = null;
            if (perms != null) {
                permissions = new HashSet<>();
                for (int i = 0; i < perms.length(); i++) permissions.add(perms.optString(i));
            }
            Map<String, Boolean> features = new HashMap<>();
            JSONObject f = j.optJSONObject("features");
            if (f != null) {
                for (Iterator<String> it = f.keys(); it.hasNext(); ) {
                    String k = it.next();
                    Object v = f.opt(k);
                    if (v instanceof Boolean) features.put(k, (Boolean) v);
                }
            }
            JSONObject cs = j.optJSONObject("callSync");
            Boolean applies = cs != null && cs.has("applies") ? cs.optBoolean("applies", true) : null;
            Boolean recEnabled = cs != null && cs.has("recordings_enabled") ? cs.optBoolean("recordings_enabled", true) : null;
            Boolean recForMe = cs != null && cs.has("recordings_for_me") ? cs.optBoolean("recordings_for_me", true) : null;
            JSONObject screen = j.optJSONObject("screen");
            boolean block = screen == null || screen.optBoolean("block", true);
            return new SessionInfo(id, role, features, permissions, applies, recEnabled, recForMe,
                cs == null ? "" : cs.optString("recordings_reason", ""),
                cs == null ? "" : cs.optString("reason", ""),
                cs == null ? "" : cs.optString("notice", ""),
                block);
        } catch (Exception e) {
            return null;
        }
    }

    /** What asking the CRM gave. */
    enum Fetch { SIGNED_IN, SIGNED_OUT, FAILED }

    /**
     * Asks the company CRM who is signed in, with the WebView's own cookie (the same trick AlertSound uses for uploaded
     * sounds). Network: call off the main thread. Never sends the cookie anywhere but the CRM's own address.
     */
    static Fetch refresh(Context context) {
        String url = MainActivity.crmBase() + "/api/auth/me";
        if (!MainActivity.isCrmAddress(url)) return Fetch.FAILED;
        String cookies = CookieManager.getInstance().getCookie(url);
        if (cookies == null || cookies.isEmpty()) return Fetch.SIGNED_OUT;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Cookie", cookies);
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code == 401) return Fetch.SIGNED_OUT;
            if (code != 200) return Fetch.FAILED;
            String body = read(conn.getInputStream(), 512 * 1024);
            return save(context, body) != null ? Fetch.SIGNED_IN : Fetch.SIGNED_OUT;
        } catch (Exception e) {
            return Fetch.FAILED;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static String read(InputStream in, int max) throws java.io.IOException {
        try (InputStream s = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            for (int n; (n = s.read(buf)) > 0; ) {
                total += n;
                if (total > max) throw new java.io.IOException("too large");
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
