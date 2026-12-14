package com.archstone.connect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * App 1.6: the lines of "Allow Archstone to work fully" (ported from the native app's PermissionRegistry,
 * CorePermissions and AlertPermissionCatalog). Plain Java: which lines a person sees on which phone, in which order,
 * and how each is asked. Reading and asking on the phone is {@link Permissions}.
 */
final class PermissionList {
    private PermissionList() {}

    static final String POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS";
    static final String READ_CALL_LOG = "android.permission.READ_CALL_LOG";
    static final String READ_MEDIA_AUDIO = "android.permission.READ_MEDIA_AUDIO";
    static final String READ_EXTERNAL_STORAGE = "android.permission.READ_EXTERNAL_STORAGE";
    static final String RECORD_AUDIO = "android.permission.RECORD_AUDIO";
    static final String FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION";
    static final String COARSE_LOCATION = "android.permission.ACCESS_COARSE_LOCATION";

    static final String NOTIFICATIONS = "notifications";
    static final String CALLS = "calls";
    static final String MICROPHONE = "microphone";
    static final String LOCATION = "location";
    static final String EXACT_ALARM = "alerts.exact_alarm";
    static final String FULL_SCREEN = "alerts.full_screen";
    static final String DO_NOT_DISTURB = "alerts.do_not_disturb";
    static final String BATTERY = "battery";
    static final String AUTOSTART = "alerts.autostart";

    /** How "Allow all" switches a line on. */
    enum Kind {
        /** Android's own permission prompt. */
        RUNTIME,
        /** A system settings screen the person answers there (battery, exact alarms, full-screen alerts, Do Not Disturb). */
        SCREEN,
        /** Guidance only: the phone cannot report it, so the line opens the place to change it (Autostart). */
        GUIDE
    }

    static final class Item {
        final String id;
        final String title;
        final String why;
        final int order;
        final boolean optional;
        final Kind kind;
        /** The runtime permissions of a RUNTIME line on this Android version (may be empty: then nothing to ask). */
        final List<String> runtime;
        /** Allowed when at least one is (precise or approximate location). */
        final boolean anyOf;

        Item(String id, String title, String why, int order, boolean optional, Kind kind, List<String> runtime, boolean anyOf) {
            this.id = id;
            this.title = title;
            this.why = why;
            this.order = order;
            this.optional = optional;
            this.kind = kind;
            this.runtime = Collections.unmodifiableList(runtime);
            this.anyOf = anyOf;
        }
    }

    /** Brands whose phones stop apps in the background unless "Autostart" is switched on by hand. */
    private static final Set<String> AUTOSTART_BRANDS = new HashSet<>(Arrays.asList(
        "xiaomi", "redmi", "poco", "oppo", "realme", "oneplus", "vivo", "iqoo", "huawei", "honor", "asus", "letv", "tecno", "infinix"));

    static boolean needsAutostart(String manufacturer) {
        return manufacturer != null && AUTOSTART_BRANDS.contains(manufacturer.trim().toLowerCase(Locale.ROOT));
    }

    /** One plain line per brand on where the Autostart switch is. */
    static String autostartHow(String manufacturer) {
        String m = manufacturer == null ? "" : manufacturer.trim().toLowerCase(Locale.ROOT);
        switch (m) {
            case "xiaomi": case "redmi": case "poco":
                return "Security app → Permissions → Autostart → switch on Archstone Connect.";
            case "oppo": case "realme": case "oneplus":
                return "Settings → Apps → Archstone Connect → Battery → allow background and auto launch.";
            case "vivo": case "iqoo":
                return "i Manager → App manager → Autostart → switch on Archstone Connect.";
            case "huawei": case "honor":
                return "Settings → Battery → App launch → Archstone Connect → Manage manually, all on.";
            default:
                return "Allow Archstone Connect to start in the background (Autostart) in your phone's settings.";
        }
    }

    /** Call sync's own choice of permission for the dialer's recording files (call sync Finder.audioPermission()). */
    static String recordingsPermission(int sdk) {
        return sdk >= 33 ? READ_MEDIA_AUDIO : READ_EXTERNAL_STORAGE;
    }

    /**
     * The lines for this person on this phone, sorted. session is null before anyone is signed in (the device list:
     * everything but the employee-only call log line).
     */
    static List<Item> items(int sdk, SessionInfo session, String manufacturer) {
        List<Item> out = new ArrayList<>();
        out.add(new Item(NOTIFICATIONS, "Notifications", "New leads, follow-up reminders and messages.", 10, false, Kind.RUNTIME,
            sdk >= 33 ? Collections.singletonList(POST_NOTIFICATIONS) : Collections.<String>emptyList(), false));
        // Employees only (admins are never tracked), Calls switched on, the server's callSync.applies, and Android 8+
        // (built-in call sync needs it). Call sync reads the call list and the dialer's own recording files; it never
        // records and never uses the microphone.
        if (sdk >= 26 && session != null && session.callSyncVisible()) {
            out.add(new Item(CALLS, "Phone & call log",
                "Your calls with customers are saved to the right lead. If your phone's own recorder is on, those recording files are uploaded too. The app itself never records.",
                20, false, Kind.RUNTIME, Arrays.asList(READ_CALL_LOG, recordingsPermission(sdk)), false));
        }
        if (session == null || (session.on("ai") && session.can("ai.use"))) {
            out.add(new Item(MICROPHONE, "Microphone",
                "Ask the AI assistant by voice and say 'Hey CRM'. Only used when you tap the mic or turn on Hey CRM, never during a phone call.",
                30, false, Kind.RUNTIME, Collections.singletonList(RECORD_AUDIO), false));
        }
        if (session == null || session.on("visits")) {
            out.add(new Item(LOCATION, "Location", "Site-visit check-in.", 40, false, Kind.RUNTIME,
                Arrays.asList(FINE_LOCATION, COARSE_LOCATION), true));
        }
        // Android 12 asks for exact alarms in settings; 13+ grants USE_EXACT_ALARM at install, so it shows as allowed.
        if (sdk >= 31) {
            out.add(new Item(EXACT_ALARM, "Exact reminder alarms", "Follow-up reminders ring at the right minute, not a few minutes late.",
                50, false, sdk <= 32 ? Kind.SCREEN : Kind.GUIDE, Collections.<String>emptyList(), false));
        }
        // Android 14+ makes full-screen alerts a special permission; earlier versions grant it at install.
        out.add(new Item(FULL_SCREEN, "Full-screen alerts", "A new lead rings like an incoming call, even on the lock screen.",
            52, false, sdk >= 34 ? Kind.SCREEN : Kind.GUIDE, Collections.<String>emptyList(), false));
        out.add(new Item(DO_NOT_DISTURB, "Ring on Do Not Disturb",
            "Ring even on silent or Do Not Disturb for urgent leads. You can leave this off.",
            54, true, Kind.SCREEN, Collections.<String>emptyList(), false));
        out.add(new Item(BATTERY, "Battery", "So reminders and call sync keep working.", 90, false, Kind.SCREEN,
            Collections.<String>emptyList(), false));
        if (needsAutostart(manufacturer)) {
            out.add(new Item(AUTOSTART, "Autostart", autostartHow(manufacturer), 92, true, Kind.GUIDE,
                Collections.<String>emptyList(), false));
        }
        Collections.sort(out, (a, b) -> a.order != b.order ? Integer.compare(a.order, b.order) : a.id.compareTo(b.id));
        return out;
    }

    /** The line with this id on the list, or null. */
    static Item find(List<Item> items, String id) {
        if (id == null) return null;
        for (Item i : items) if (i.id.equals(id)) return i;
        return null;
    }
}
