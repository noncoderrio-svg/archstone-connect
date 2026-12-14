package com.archstone.connect;

/** App 1.6: is the app the CRM offers (GET /public/app-info, android.version) newer than this one? Ported from native. */
final class UpdateCheck {
    private UpdateCheck() {}

    /** "1.10" vs "1.6": compares dotted numbers; anything that isn't a number counts as 0. */
    static int compare(String a, String b) {
        String[] x = (a == null ? "" : a.trim()).split("[.\\- ]");
        String[] y = (b == null ? "" : b.trim()).split("[.\\- ]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int d = Integer.compare(num(x, i), num(y, i));
            if (d != 0) return d;
        }
        return 0;
    }

    private static int num(String[] parts, int i) {
        if (i >= parts.length) return 0;
        try {
            return Integer.parseInt(parts[i]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static boolean isNewer(String server, String installed) {
        return server != null && !server.trim().isEmpty() && compare(server, installed) > 0;
    }
}
