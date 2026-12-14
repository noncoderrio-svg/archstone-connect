package com.archstone.connect;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class PermissionListTest {
    private static List<String> ids(List<PermissionList.Item> items) {
        List<String> out = new ArrayList<>();
        for (PermissionList.Item i : items) out.add(i.id);
        return out;
    }

    @Test
    public void employeeSeesCallLogLineWithAudioFiles() {
        List<PermissionList.Item> items = PermissionList.items(34, ShellTestData.person("sales", true, "ai.use"), "samsung");
        PermissionList.Item calls = PermissionList.find(items, PermissionList.CALLS);
        assertNotNull(calls);
        assertEquals(Arrays.asList(PermissionList.READ_CALL_LOG, PermissionList.READ_MEDIA_AUDIO), calls.runtime);
    }

    @Test
    public void audioPermissionFollowsAndroidVersion() {
        PermissionList.Item calls = PermissionList.find(PermissionList.items(30, ShellTestData.person("sales", true), "google"), PermissionList.CALLS);
        assertEquals(Arrays.asList(PermissionList.READ_CALL_LOG, PermissionList.READ_EXTERNAL_STORAGE), calls.runtime);
    }

    @Test
    public void adminsOwnersAndSuperAdminsNeverSeeCallLog() {
        for (String role : new String[] { "admin", "super_admin", "owner", "Admin", "superadmin" }) {
            List<PermissionList.Item> items = PermissionList.items(34, ShellTestData.person(role, true), "samsung");
            assertNull(role, PermissionList.find(items, PermissionList.CALLS));
        }
    }

    @Test
    public void callLogHiddenWhenServerSaysCallSyncDoesNotApply() {
        assertNull(PermissionList.find(PermissionList.items(34, ShellTestData.person("sales", false), "x"), PermissionList.CALLS));
    }

    @Test
    public void callLogHiddenWhenCallsSwitchedOffOrBeforeSignInOrAndroid7() {
        Map<String, Boolean> off = new HashMap<>();
        off.put("calls", false);
        assertNull(PermissionList.find(PermissionList.items(34, ShellTestData.withFeatures("sales", off), "x"), PermissionList.CALLS));
        assertNull(PermissionList.find(PermissionList.items(34, null, "x"), PermissionList.CALLS));
        assertNull(PermissionList.find(PermissionList.items(25, ShellTestData.person("sales", true), "x"), PermissionList.CALLS));
    }

    @Test
    public void olderServerWithoutCallSyncBlockFallsBackToRole() {
        assertNotNull(PermissionList.find(PermissionList.items(34, ShellTestData.person("sales", null), "x"), PermissionList.CALLS));
    }

    @Test
    public void microphoneOnlyWithAiOnAndAllowed() {
        assertNotNull(PermissionList.find(PermissionList.items(34, ShellTestData.person("sales", true, "ai.use"), "x"), PermissionList.MICROPHONE));
        assertNull(PermissionList.find(PermissionList.items(34, ShellTestData.person("sales", true), "x"), PermissionList.MICROPHONE));
        Map<String, Boolean> aiOff = new HashMap<>();
        aiOff.put("ai", false);
        assertNull(PermissionList.find(PermissionList.items(34, ShellTestData.withFeatures("sales", aiOff), "x"), PermissionList.MICROPHONE));
    }

    @Test
    public void locationOnlyWithVisits() {
        Map<String, Boolean> visitsOff = new HashMap<>();
        visitsOff.put("visits", false);
        assertNull(PermissionList.find(PermissionList.items(34, ShellTestData.withFeatures("sales", visitsOff), "x"), PermissionList.LOCATION));
        PermissionList.Item loc = PermissionList.find(PermissionList.items(34, ShellTestData.withFeatures("sales", new HashMap<>()), "x"), PermissionList.LOCATION);
        assertTrue(loc.anyOf);
    }

    @Test
    public void orderMatchesNativeApp() {
        List<PermissionList.Item> items = PermissionList.items(34, ShellTestData.person("sales", true, "ai.use"), "Xiaomi");
        assertEquals(Arrays.asList("notifications", "calls", "microphone", "location", "alerts.exact_alarm", "alerts.full_screen",
            "alerts.do_not_disturb", "battery", "alerts.autostart"), ids(items));
    }

    @Test
    public void autostartOnlyOnBrandsThatNeedIt() {
        assertNotNull(PermissionList.find(PermissionList.items(34, null, " Vivo "), PermissionList.AUTOSTART));
        assertNull(PermissionList.find(PermissionList.items(34, null, "samsung"), PermissionList.AUTOSTART));
        assertTrue(PermissionList.find(PermissionList.items(34, null, "oppo"), PermissionList.AUTOSTART).optional);
        assertTrue(PermissionList.autostartHow("redmi").startsWith("Security app"));
    }

    @Test
    public void exactAlarmAndFullScreenScreensByAndroidVersion() {
        assertNull(PermissionList.find(PermissionList.items(30, null, "x"), PermissionList.EXACT_ALARM));
        assertEquals(PermissionList.Kind.SCREEN, PermissionList.find(PermissionList.items(31, null, "x"), PermissionList.EXACT_ALARM).kind);
        assertEquals(PermissionList.Kind.SCREEN, PermissionList.find(PermissionList.items(32, null, "x"), PermissionList.EXACT_ALARM).kind);
        assertEquals(PermissionList.Kind.GUIDE, PermissionList.find(PermissionList.items(33, null, "x"), PermissionList.EXACT_ALARM).kind);
        assertEquals(PermissionList.Kind.GUIDE, PermissionList.find(PermissionList.items(33, null, "x"), PermissionList.FULL_SCREEN).kind);
        assertEquals(PermissionList.Kind.SCREEN, PermissionList.find(PermissionList.items(34, null, "x"), PermissionList.FULL_SCREEN).kind);
    }

    @Test
    public void notificationsPromptOnlyOnAndroid13Plus() {
        assertTrue(PermissionList.find(PermissionList.items(32, null, "x"), PermissionList.NOTIFICATIONS).runtime.isEmpty());
        assertEquals(Arrays.asList(PermissionList.POST_NOTIFICATIONS), PermissionList.find(PermissionList.items(33, null, "x"), PermissionList.NOTIFICATIONS).runtime);
    }

    @Test
    public void doNotDisturbIsOptionalAndBatteryIsNot() {
        List<PermissionList.Item> items = PermissionList.items(34, null, "x");
        assertTrue(PermissionList.find(items, PermissionList.DO_NOT_DISTURB).optional);
        assertFalse(PermissionList.find(items, PermissionList.BATTERY).optional);
    }
}
