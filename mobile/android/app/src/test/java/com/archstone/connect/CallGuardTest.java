package com.archstone.connect;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CallGuardTest {
    @Test
    public void callModesBlockTheMicrophone() {
        assertTrue(CallGuard.inCall(CallGuard.MODE_IN_CALL, null));
        assertTrue(CallGuard.inCall(CallGuard.MODE_IN_COMMUNICATION, null)); // WhatsApp / video calls
        assertTrue(CallGuard.inCall(CallGuard.MODE_RINGTONE, null));
        assertTrue(CallGuard.inCall(CallGuard.MODE_CALL_SCREENING, null));
    }

    @Test
    public void normalModeIsFreeUnlessThePhoneSaysACallIsOn() {
        assertFalse(CallGuard.inCall(CallGuard.MODE_NORMAL, null));
        assertFalse(CallGuard.inCall(CallGuard.MODE_NORMAL, CallGuard.CALL_STATE_IDLE));
        assertTrue(CallGuard.inCall(CallGuard.MODE_NORMAL, 1)); // ringing
        assertTrue(CallGuard.inCall(CallGuard.MODE_NORMAL, 2)); // off hook
    }
}
