package com.archstone.connect;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import org.junit.Test;

public class SessionInfoTest {
    private static SessionInfo rec(Boolean enabled, Boolean forMe, String reason) {
        return new SessionInfo(1, "sales", new HashMap<>(), new HashSet<>(), true, enabled, forMe, reason, "", "", true);
    }

    @Test
    public void employeeRule() {
        assertTrue(ShellTestData.person("sales", true).isEmployee());
        assertTrue(ShellTestData.person("manager", true).isEmployee());
        assertFalse(ShellTestData.person("admin", true).isEmployee());
        assertFalse(ShellTestData.person(" OWNER ", true).isEmployee());
        assertFalse(ShellTestData.person("", true).isEmployee());
    }

    @Test
    public void adminNeverSeesCallSyncEvenIfServerSaysApplies() {
        assertFalse(ShellTestData.person("admin", true).callSyncVisible());
        assertTrue(ShellTestData.person("sales", true).callSyncVisible());
        assertFalse(ShellTestData.person("sales", false).callSyncVisible());
    }

    @Test
    public void unknownFeatureCountsAsOnAndUnknownPermissionsAsAllowed() {
        SessionInfo s = ShellTestData.withFeatures("sales", new HashMap<>());
        assertTrue(s.on("visits"));
        assertTrue(s.can("ai.use"));
        assertFalse(ShellTestData.person("sales", true).can("ai.use"));
        assertTrue(ShellTestData.person("sales", true, "ai.use").can("ai.use"));
    }

    @Test
    public void recordingsUploadFlag() {
        assertTrue(rec(true, true, "").recordingsOn());
        assertFalse(rec(true, false, "You are excluded from call recording by company policy.").recordingsOn());
        assertEquals("You are excluded from call recording by company policy.", rec(true, false, "You are excluded from call recording by company policy.").recordingsOffLine());
        assertFalse(rec(false, null, "").recordingsOn());
        assertEquals("Recording upload is off (admin).", rec(false, null, "").recordingsOffLine());
        assertTrue(rec(null, null, "").recordingsOn());
    }
}
