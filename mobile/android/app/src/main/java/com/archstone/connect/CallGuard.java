package com.archstone.connect;

import android.content.Context;
import android.media.AudioManager;
import android.telephony.TelephonyManager;

/**
 * App 1.6: is a phone call (or a WhatsApp / video call) ringing or going on? Then the AI assistant never opens the
 * microphone and "Hey CRM" does not listen (ported from the native app's CallCheck / PhoneCallGuard).
 * The audio mode needs no permission. The phone's call state needs READ_PHONE_STATE on Android 12+, which this app
 * does not ask for: there the audio mode alone decides.
 */
final class CallGuard {
    private CallGuard() {}

    // android.media.AudioManager modes and TelephonyManager call states (the same numbers on every Android version).
    static final int MODE_NORMAL = 0;
    static final int MODE_RINGTONE = 1;
    static final int MODE_IN_CALL = 2;
    static final int MODE_IN_COMMUNICATION = 3;
    static final int MODE_CALL_SCREENING = 4;
    static final int MODE_CALL_REDIRECT = 5;
    static final int MODE_COMMUNICATION_REDIRECT = 6;
    static final int CALL_STATE_IDLE = 0;

    /** callState is null when the phone would not say (no phone permission). */
    static boolean inCall(int audioMode, Integer callState) {
        return audioMode == MODE_RINGTONE || audioMode == MODE_IN_CALL || audioMode == MODE_IN_COMMUNICATION
            || audioMode == MODE_CALL_SCREENING || audioMode == MODE_CALL_REDIRECT || audioMode == MODE_COMMUNICATION_REDIRECT
            || (callState != null && callState != CALL_STATE_IDLE);
    }

    @SuppressWarnings("deprecation")
    static boolean inCall(Context context) {
        int mode = MODE_NORMAL;
        try {
            AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audio != null) mode = audio.getMode();
        } catch (RuntimeException ignored) { }
        Integer state = null;
        try {
            TelephonyManager phone = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
            if (phone != null) state = phone.getCallState();
        } catch (SecurityException ignored) {
            // Android 12+ without the phone permission: the audio mode decides.
        } catch (RuntimeException ignored) { }
        return inCall(mode, state);
    }
}
