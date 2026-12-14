package com.archstone.connect;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * App 1.6: which links leave the app. Capacitor's allowNavigation ["*"] keeps every http(s) page inside the CRM's
 * WebView, so WhatsApp, maps and dialer links opened the website inside the app. These go to the phone's own apps.
 * Plain Java (LinksTest).
 */
final class Links {
    private Links() {}

    private static final Set<String> APP_SCHEMES = new HashSet<>(Arrays.asList(
        "tel", "sms", "smsto", "mms", "mmsto", "mailto", "whatsapp", "intent", "geo", "upi", "market"));
    private static final Set<String> APP_HOSTS = new HashSet<>(Arrays.asList(
        "wa.me", "api.whatsapp.com", "chat.whatsapp.com", "web.whatsapp.com", "maps.google.com", "maps.app.goo.gl", "goo.gl",
        "play.google.com"));

    /** True when the link should open in another app (the dialer, WhatsApp, Maps, mail) instead of the CRM's WebView. */
    static boolean opensOutside(String scheme, String host, String path) {
        if (scheme == null) return false;
        String s = scheme.toLowerCase(Locale.ROOT);
        if (APP_SCHEMES.contains(s)) return true;
        if (!"http".equals(s) && !"https".equals(s)) return false;
        String h = host == null ? "" : host.toLowerCase(Locale.ROOT);
        if (APP_HOSTS.contains(h)) {
            // goo.gl is only Maps' short links (goo.gl/maps/...).
            return !"goo.gl".equals(h) || (path != null && path.startsWith("/maps"));
        }
        // google.com/maps and www.google.com/maps
        return ("google.com".equals(h) || "www.google.com".equals(h)) && path != null && path.startsWith("/maps");
    }

    /** Only paths inside the CRM may be opened from a notification or an app screen (the web's safeLink). */
    static String safeLink(String link) {
        if (link == null) return "";
        String l = link.trim();
        if (!l.startsWith("/") || l.startsWith("//") || l.startsWith("/\\")) return "";
        for (int i = 0; i < l.length(); i++) if (Character.isISOControl(l.charAt(i))) return "";
        return l.length() > 500 ? "" : l;
    }

    /** A file name from a download, made safe to save: no folders, no odd characters, never empty. */
    static String fileName(String wanted, String fallback) {
        String n = wanted == null ? "" : wanted.trim();
        int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        if (slash >= 0) n = n.substring(slash + 1);
        n = n.replaceAll("[^A-Za-z0-9._ ()\\-]", "_").replaceAll("^[.\\s]+", "");
        if (n.length() > 120) n = n.substring(n.length() - 120);
        if (n.isEmpty()) n = fallback == null || fallback.isEmpty() ? "download" : fallback;
        return n;
    }

    /** The file name in a Content-Disposition header ("attachment; filename=\"x.csv\""), or "". */
    static String dispositionName(String header) {
        if (header == null) return "";
        java.util.regex.Matcher star = java.util.regex.Pattern.compile("filename\\*\\s*=\\s*(?:UTF-8|utf-8)''([^;]+)").matcher(header);
        if (star.find()) {
            try {
                return java.net.URLDecoder.decode(star.group(1).trim(), "UTF-8");
            } catch (Exception ignored) { }
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("filename\\s*=\\s*\"?([^\";]+)\"?").matcher(header);
        return m.find() ? m.group(1).trim() : "";
    }
}
