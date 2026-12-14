package com.archstone.connect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * App 1.6: the plain decisions behind the call recordings screens (ported from the native RecordingsLogic.kt), kept
 * apart from the screens so they are checked on the laptop (RecordingLogicTest). Steps are named as call sync's
 * CheckStep names them.
 */
final class RecordingLogic {
    private RecordingLogic() {}

    /** Which body the folder card shows. */
    enum FolderCard {
        /** Folders the employee chose: each can be removed; "Reset to automatic". */
        MANUAL,
        /** The folder the search found and kept. */
        AUTO,
        /** The search found folders but none clearly wins: offer the top three. */
        CANDIDATES,
        /** Nothing found: the maker's usual folder, Find again, Choose folder. */
        NONE
    }

    static FolderCard card(String mode, boolean detectionFound) {
        if ("manual".equals(mode)) return FolderCard.MANUAL;
        if ("auto".equals(mode)) return FolderCard.AUTO;
        return detectionFound ? FolderCard.CANDIDATES : FolderCard.NONE;
    }

    /** What a fix button does. Settings pages bring the employee back here, then the step runs again. */
    enum Fix { PERMISSION, FOLDER_PICKER, OPEN_SETUP, SETTINGS_PAGE, CONNECT, RETRY, NONE }

    /** call sync's FixAction name → what this screen does. */
    static Fix fix(String fixAction, boolean hasPermission) {
        if (fixAction == null) return Fix.NONE;
        switch (fixAction) {
            case "REQUEST_PERMISSION": return hasPermission ? Fix.PERMISSION : Fix.SETTINGS_PAGE;
            case "CHOOSE_FOLDER": return Fix.FOLDER_PICKER;
            case "FIND_FOLDER_AGAIN": return Fix.OPEN_SETUP;
            case "OPEN_NOTIFICATION_SETTINGS":
            case "OPEN_BATTERY_SETTINGS":
            case "OPEN_AUTOSTART_SETTINGS":
            case "OPEN_RECORDER_SETTINGS":
            case "OPEN_APP_SETTINGS":
                return Fix.SETTINGS_PAGE;
            case "SIGN_IN": return Fix.CONNECT;
            case "RETRY": return Fix.RETRY;
            default: return Fix.NONE;
        }
    }

    /** Which later steps use what a step found or allowed. */
    private static final Map<String, Set<String>> DEPENDS = new HashMap<>();
    static {
        DEPENDS.put("CALL_LOG", set("LATEST_CALL", "MATCH", "TEST_UPLOAD"));
        DEPENDS.put("AUDIO_OR_FOLDER", set("FOLDER", "LATEST_CALL", "MATCH", "TEST_UPLOAD"));
        DEPENDS.put("SERVER", set("ALLOWED", "TEST_UPLOAD"));
        DEPENDS.put("FOLDER", set("LATEST_CALL", "MATCH", "TEST_UPLOAD"));
        DEPENDS.put("LATEST_CALL", set("MATCH", "TEST_UPLOAD"));
        DEPENDS.put("MATCH", set("TEST_UPLOAD"));
    }

    private static Set<String> set(String... s) {
        return new HashSet<>(Arrays.asList(s));
    }

    /** The steps to run again after a fix: the step itself and every later step shown that builds on it, in order. */
    static List<String> rerunFrom(String step, List<String> shown) {
        Set<String> after = DEPENDS.containsKey(step) ? DEPENDS.get(step) : Collections.<String>emptySet();
        List<String> out = new ArrayList<>();
        for (String s : shown) if (s.equals(step) || after.contains(s)) out.add(s);
        return out;
    }

    /** The headline of "Test call recording", from each row's state name (null = not run yet). */
    static String summary(List<String> states, boolean running) {
        int done = 0, failed = 0, warned = 0;
        for (String s : states) {
            if (s == null) continue;
            done++;
            if ("FAIL".equals(s)) failed++;
            if ("WARN".equals(s)) warned++;
        }
        if (running) return "Checking… " + done + " of " + states.size();
        if (done == 0) return "Checks each step from the call list to the upload. Takes about a minute.";
        if (done < states.size()) return done + " of " + states.size() + " checked.";
        if (failed == 0 && warned == 0) return "All good. Your call recordings will reach the CRM.";
        StringBuilder b = new StringBuilder();
        if (failed > 0) b.append(failed).append(failed == 1 ? " step needs a fix" : " steps need a fix");
        if (warned > 0) b.append(failed > 0 ? ", " : "").append(warned).append(warned == 1 ? " warning" : " warnings");
        return b.append(".").toString();
    }

    /** The CRM's verdict on a device report, said plainly. */
    static String verdict(String status) {
        String s = status == null ? "" : status.trim().toLowerCase(java.util.Locale.ROOT);
        switch (s) {
            case "compatible": return "Sent. The CRM says this phone works with call recordings.";
            case "partial": return "Sent. The CRM says this phone works partly with call recordings.";
            case "not_compatible":
            case "incompatible": return "Sent. The CRM says this phone does not work with call recordings yet.";
            default: return "Sent to your admin.";
        }
    }
}
