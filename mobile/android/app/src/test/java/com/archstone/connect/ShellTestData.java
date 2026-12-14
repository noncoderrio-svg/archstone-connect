package com.archstone.connect;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

final class ShellTestData {
    private ShellTestData() {}

    static SessionInfo person(String role, Boolean applies, String... permissions) {
        return new SessionInfo(7, role, new HashMap<>(), new HashSet<>(Arrays.asList(permissions)), applies, true, true, "", "", "", true);
    }

    static SessionInfo withFeatures(String role, Map<String, Boolean> features) {
        return new SessionInfo(7, role, features, null, null, null, null, "", "", "", true);
    }
}
